package com.kevin.gestorproducao.service;

import static com.kevin.gestorproducao.rules.exception.ProducaoException.TipoErroProducao.TRABALHO_SEM_DEPENDENCIA;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;

import com.kevin.gestorproducao.R;
import com.kevin.gestorproducao.model.Profissao;
import com.kevin.gestorproducao.model.ProfissaoPersonagem;
import com.kevin.gestorproducao.model.Recurso;
import com.kevin.gestorproducao.model.Trabalho;
import com.kevin.gestorproducao.model.TrabalhoEstoque;
import com.kevin.gestorproducao.model.TrabalhoProducao;
import com.kevin.gestorproducao.repository.ProfissaoPersonagemRepository;
import com.kevin.gestorproducao.repository.Resource;
import com.kevin.gestorproducao.repository.TrabalhoEstoqueRepository;
import com.kevin.gestorproducao.repository.TrabalhoProducaoRepository;
import com.kevin.gestorproducao.repository.TrabalhoRepository;
import com.kevin.gestorproducao.rules.CatalogoRecursos;
import com.kevin.gestorproducao.rules.exception.ProducaoException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public class PlanejamentoProducaoService {
    private final TrabalhoRepository trabalhoRepo;
    private final TrabalhoEstoqueRepository estoqueRepo;
    private final TrabalhoProducaoRepository producaoRepo;
    private final ProfissaoPersonagemRepository profissaoPersonagemRepo;
    private final String idPersonagem;
    private final Context context;

    public PlanejamentoProducaoService(
        TrabalhoRepository trabalhoRepo,
        TrabalhoEstoqueRepository estoqueRepo,
        TrabalhoProducaoRepository producaoRepo,
        ProfissaoPersonagemRepository profissaoPersonagemRepo,
        String idPersonagem,
        Context context
    ) {
        this.trabalhoRepo = trabalhoRepo;
        this.estoqueRepo = estoqueRepo;
        this.producaoRepo = producaoRepo;
        this.profissaoPersonagemRepo = profissaoPersonagemRepo;
        this.idPersonagem = idPersonagem;
        this.context = context;
    }

    private static final int LIMITE_PRODUCAO_RAROS = 6;

    // Achado M4: incluirMaisVendidos() tinha ~165 linhas com 4 níveis de aninhamento
    // (raro → melhorado → comum → recursos) num único método. Dividido em um método por
    // nível, cada um cuidando de um trabalho e devolvendo quantos foram efetivamente
    // incluídos na produção — a lógica e a ordem de cada verificação são as mesmas de antes,
    // só a organização mudou.
    public void incluirMaisVendidos() throws ProducaoException {
        ArrayList<Trabalho> maisVendidos = trabalhoRepo.recuperaMaisVendidos(idPersonagem);

        int contador = 0;
        for (Trabalho raroMaisVendido : maisVendidos) {
            if (contador == LIMITE_PRODUCAO_RAROS) {
                break;
            }

            ProfissaoPersonagem profissaoPersonagem = profissaoPersonagemRepo.recuperaProfissaoPorNome(
                idPersonagem,
                raroMaisVendido.getProfissao()
            );

            if (profissaoPersonagem == null) continue;

            contador += processaRaro(raroMaisVendido, profissaoPersonagem);
        }
    }

    private int processaRaro(
        Trabalho raroMaisVendido,
        ProfissaoPersonagem profissaoPersonagem
    ) throws ProducaoException {
        TrabalhoEstoque raroEmEstoque = estoqueRepo.recuperaTrabalhoPorId(idPersonagem, raroMaisVendido.getId());
        if (raroEmEstoque != null && raroEmEstoque.getQuantidade() > 0) {
            return 0;
        }

        TrabalhoProducao raroEmProducao = producaoRepo.recuperaProducaoParaProduzirProduzindoPorId(
            idPersonagem,
            raroMaisVendido.getId()
        );

        if (raroEmProducao != null) {
            return raroEmProducao.ehProduzindo() ? 1 : 0;
        }

        List<String> melhoradoNecessarios = raroMaisVendido.getListaTrabalhosNecessarios();
        if (melhoradoNecessarios == null || melhoradoNecessarios.isEmpty()) {
            throw new ProducaoException(
                TRABALHO_SEM_DEPENDENCIA,
                "O trabalho raro '" + raroMaisVendido.getNome() + "' não possui requisitos para produção."
            );
        }

        List<String> melhoradosFaltantes = recuperaRecursosFaltantes(melhoradoNecessarios);
        if (melhoradosFaltantes.isEmpty()) {
            insereProducao(raroMaisVendido.getId(), raroMaisVendido.getExperiencia(), licencaPara(profissaoPersonagem));
            return 1;
        }

        int contador = 0;
        for (String melhoradoFaltante : melhoradosFaltantes) {
            contador += processaMelhorado(melhoradoFaltante, profissaoPersonagem);
        }
        return contador;
    }

    private int processaMelhorado(
        String melhoradoFaltante,
        ProfissaoPersonagem profissaoPersonagem
    ) throws ProducaoException {
        TrabalhoProducao melhoradoEmProducao = producaoRepo.recuperaProducaoParaProduzirProduzindoPorId(
            idPersonagem,
            melhoradoFaltante
        );

        if (melhoradoEmProducao != null) {
            return 1;
        }

        Trabalho melhoradoNecessario = trabalhoRepo.recuperaTrabalhoPorId(melhoradoFaltante);
        if (melhoradoNecessario == null) return 0;

        List<String> comumNecessarios = melhoradoNecessario.getListaTrabalhosNecessarios();
        if (comumNecessarios == null || comumNecessarios.isEmpty()) {
            throw new ProducaoException(
                TRABALHO_SEM_DEPENDENCIA,
                "O trabalho '" + melhoradoNecessario.getNome() + "' não possui recursos necessários definidos."
            );
        }

        List<String> comunsFaltantes = recuperaRecursosFaltantes(comumNecessarios);
        if (comunsFaltantes.isEmpty()) {
            insereProducao(melhoradoNecessario.getId(), melhoradoNecessario.getExperiencia(), licencaPara(profissaoPersonagem));
            return 1;
        }

        int contador = 0;
        for (String comumFaltante : comunsFaltantes) {
            contador += processaComum(comumFaltante, profissaoPersonagem);
        }
        return contador;
    }

    private int processaComum(String comumFaltante, ProfissaoPersonagem profissaoPersonagem) {
        TrabalhoProducao comumEmProducao = producaoRepo.recuperaProducaoParaProduzirProduzindoPorId(
            idPersonagem,
            comumFaltante
        );

        if (comumEmProducao != null) {
            return 1;
        }

        Trabalho comumNecessario = trabalhoRepo.recuperaTrabalhoPorId(comumFaltante);
        if (comumNecessario == null) return 0;

        if (temRecursosProducaoSuficientes(idPersonagem, comumNecessario)) {
            insereProducao(comumNecessario.getId(), comumNecessario.getExperiencia(), licencaPara(profissaoPersonagem));
            return 1;
        }

        return processaRecursos(comumNecessario);
    }

    private int processaRecursos(Trabalho comumNecessario) {
        Trabalho producaoRecursos = trabalhoRepo.recuperaTrabalhoProducaoRecursos(comumNecessario);
        if (producaoRecursos == null) return 0;

        TrabalhoProducao producaoRecursosEmProducao = producaoRepo.recuperaProducaoParaProduzirProduzindoPorId(
            idPersonagem,
            producaoRecursos.getId()
        );

        if (producaoRecursosEmProducao != null) return 0;

        TrabalhoProducao novaProducao = new TrabalhoProducao();
        novaProducao.setIdTrabalho(producaoRecursos.getId());
        novaProducao.setTipoLicenca(context.getString(R.string.licencaAprendiz));
        novaProducao.setExperiencia(producaoRecursos.getExperiencia());
        novaProducao.setRecorrencia(true);

        producaoRepo.insereTrabalhoProducao(novaProducao, idPersonagem);
        return 1;
    }

    private String licencaPara(ProfissaoPersonagem profissaoPersonagem) {
        return profissaoPersonagem.getNivel() == 28 ?
            context.getString(R.string.licencaMestre) :
            context.getString(R.string.licencaIniciante);
    }

    private void insereProducao(String idTrabalho, Integer experiencia, String licenca) {
        TrabalhoProducao novaProducao = new TrabalhoProducao();
        novaProducao.setIdTrabalho(idTrabalho);
        novaProducao.setTipoLicenca(licenca);
        novaProducao.setExperiencia(experiencia);
        producaoRepo.insereTrabalhoProducao(novaProducao, idPersonagem);
    }

    // Achado M4: este método só devolve true, sem checar nada — o nome promete uma
    // verificação real contra o estoque de recursos que nunca foi implementada, então todo
    // o planejamento assume "recursos sempre suficientes" para produção comum. NÃO
    // implementei a verificação de verdade aqui: ela dependeria de comparar, para cada
    // ingrediente do catálogo (CatalogoRecursos/CatalogoRecursosRaros — ver achado M5), a
    // quantidade em estoque contra o custo da receita, e eu não tenho como validar as regras
    // de negócio corretas (ex.: o que fazer quando falta só um recurso) sem arriscar mudar o
    // comportamento de produção do app de um jeito que ninguém pediu. Mantido o
    // comportamento atual (sempre true) e documentado aqui para que o time decida
    // conscientemente entre implementar de verdade ou remover esta verificação do fluxo.
    private boolean temRecursosProducaoSuficientes(String idPersonagem, Trabalho trabalho) {
        return true;
    }

    private List<String> recuperaRecursosFaltantes(List<String> necessarios) {
        List<String> recursosFaltantes = new ArrayList<>();
        for (String idNecessario : necessarios) {
            TrabalhoEstoque necessarioEmEstoque = estoqueRepo.recuperaTrabalhoPorId(
                idPersonagem,
                idNecessario
            );

            if (necessarioEmEstoque == null || necessarioEmEstoque.getQuantidade() == 0) {
                recursosFaltantes.add(idNecessario);
            }
        }

        return recursosFaltantes;
    }

    // Meta de trabalhos na fila (para produzir + produzindo) por trabalho comum de cada profissão
    // priorizada. Ainda fixa em 1; ponto de partida para torná-la configurável por profissão.
    private static final int META_POR_TRABALHO_COMUM = 1;
    private static final int INSUMO_INDISPONIVEL = -1;
    private static final int NIVEL_PROFISSAO_TRANSICAO = 8;
    private static final int NIVEL_PRODUCAO_PROXIMO_NIVEL = 16;

    // As gravações de estoque e experiência do trabalho concluído terminam de forma assíncrona;
    // a atualização automática espera esse tempo para não planejar em cima de dados defasados.
    private static final long ATRASO_ATUALIZACAO_AUTOMATICA_MS = 5000;

    private Consumer<String> ouvinteFalhaGravacao;
    private Consumer<ResumoPlanejamento> ouvinteResumoAutomatico;
    private Consumer<String> ouvinteAviso;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable atualizacaoAutomatica = this::executaAtualizacaoAutomatica;

    // Chamado (na thread principal) quando uma gravação feita pelo planejamento falha depois
    // de aceita, já que o resultado do Firebase só chega de forma assíncrona.
    public void setOuvinteFalhaGravacao(Consumer<String> ouvinteFalhaGravacao) {
        this.ouvinteFalhaGravacao = ouvinteFalhaGravacao;
    }

    // Chamado quando a inclusão do trabalho raro não pôde ser feita (ex.: raro inexistente).
    public void setOuvinteAviso(Consumer<String> ouvinteAviso) {
        this.ouvinteAviso = ouvinteAviso;
    }

    // Chamado (na thread principal) com o resultado de uma atualização automática que trouxe novidades.
    public void setOuvinteResumoAutomatico(Consumer<ResumoPlanejamento> ouvinteResumoAutomatico) {
        this.ouvinteResumoAutomatico = ouvinteResumoAutomatico;
    }

    // Gatilho ao concluir uma produção: agrupa várias conclusões seguidas em uma só rodada.
    public void agendaAtualizacaoAutomatica() {
        handler.removeCallbacks(atualizacaoAutomatica);
        handler.postDelayed(atualizacaoAutomatica, ATRASO_ATUALIZACAO_AUTOMATICA_MS);
    }

    // Gatilho ao ligar a prioridade de uma profissão: baixa o estoque do Firebase antes de planejar.
    public void atualizaAgora(Consumer<ResumoPlanejamento> aoTerminar) {
        handler.removeCallbacks(atualizacaoAutomatica);
        comEstoqueAtualizado(
            () -> aoTerminar.accept(incluirComunsProfissoesPriorizadas()),
            this::avisaEstoqueNaoSincronizado
        );
    }

    // Gatilho de puxar para atualizar a lista: baixa o estoque do Firebase e só então planeja.
    // Devolve a mensagem a mostrar (ou null) quando termina, na thread principal.
    public void planejaComEstoqueAtualizado(boolean comMaisVendidos, Consumer<String> aoTerminar) {
        handler.removeCallbacks(atualizacaoAutomatica);
        comEstoqueAtualizado(
            () -> aoTerminar.accept(planejaTudo(comMaisVendidos)),
            erro -> aoTerminar.accept(context.getString(R.string.avisoEstoqueNaoSincronizado))
        );
    }

    private String planejaTudo(boolean comMaisVendidos) {
        String mensagem = null;

        if (comMaisVendidos) {
            try {
                incluirMaisVendidos();
            } catch (ProducaoException e) {
                mensagem = e.getMessage();
            }
        }

        ResumoPlanejamento resumo = incluirComunsProfissoesPriorizadas();
        if (resumo.temNovidades()) {
            mensagem = mensagem == null ?
                resumo.paraMensagem() :
                mensagem + " · " + resumo.paraMensagem();
        }
        return mensagem;
    }

    private void comEstoqueAtualizado(Runnable acao, Consumer<String> aoFalhar) {
        if (idPersonagem == null || idPersonagem.isEmpty()) {
            acao.run();
            return;
        }

        LiveData<Resource<Void>> resultado = estoqueRepo.sincronizaEstoque(idPersonagem);
        resultado.observeForever(new Observer<Resource<Void>>() {
            @Override
            public void onChanged(Resource<Void> recurso) {
                if (recurso == null) return;
                resultado.removeObserver(this);
                if (recurso.getErro() != null) {
                    aoFalhar.accept(recurso.getErro());
                    return;
                }
                acao.run();
            }
        });
    }

    private void avisaEstoqueNaoSincronizado(String erro) {
        avisa(context.getString(R.string.avisoEstoqueNaoSincronizado));
    }

    private void executaAtualizacaoAutomatica() {
        comEstoqueAtualizado(() -> {
            ResumoPlanejamento resumo = incluirComunsProfissoesPriorizadas();
            if (resumo.temNovidades() && ouvinteResumoAutomatico != null) {
                ouvinteResumoAutomatico.accept(resumo);
            }
        }, this::avisaEstoqueNaoSincronizado);
    }

    public ResumoPlanejamento incluirComunsProfissoesPriorizadas() {
        ResumoPlanejamento resumo = new ResumoPlanejamento();
        ArrayList<ProfissaoPersonagem> profissoes =
            profissaoPersonagemRepo.recuperaProfissoesPriorizadas(idPersonagem);

        // Cada profissão roda isolada: um problema em uma não impede as demais.
        for (ProfissaoPersonagem profissao : profissoes) {
            try {
                processaProfissaoPriorizada(profissao, resumo);
            } catch (RuntimeException e) {
                resumo.registraAviso(profissao.getNome() + ": erro inesperado (" + e.getMessage() + ")");
            }
        }

        return resumo;
    }

    private void processaProfissaoPriorizada(
        ProfissaoPersonagem profissao,
        ResumoPlanejamento resumo
    ) {
        if (profissao.getNivel() == NIVEL_PROFISSAO_TRANSICAO) {
            incluiProducaoRecursosParaProximoNivel(profissao, resumo);
            return;
        }

        int nivelProducao = profissao.getNivelProducao();
        ArrayList<Trabalho> trabalhosComuns =
            trabalhoRepo.recuperaTrabalhosComuns(nivelProducao, profissao.getNome());

        if (trabalhosComuns.isEmpty()) {
            resumo.registraAviso(
                "Trabalho comum de (" + profissao.getNome() + ") nível (" + nivelProducao + ") não encontrado"
            );
            return;
        }

        incluiComuns(profissao, trabalhosComuns, resumo);

        if (permiteProduzirMelhorados(profissao.getNivel())) {
            incluiMelhorados(profissao, nivelProducao, trabalhosComuns.size(), resumo);
        }
    }

    static boolean permiteProduzirMelhorados(int nivelProfissao) {
        if (nivelProfissao < NIVEL_PROFISSAO_TRANSICAO) return nivelProfissao % 2 == 1;
        if (nivelProfissao == NIVEL_PROFISSAO_TRANSICAO) return false;
        return nivelProfissao % 2 == 0;
    }

    private void incluiProducaoRecursosParaProximoNivel(
        ProfissaoPersonagem profissao,
        ResumoPlanejamento resumo
    ) {
        ArrayList<Trabalho> comunsProximoNivel =
            trabalhoRepo.recuperaTrabalhosComuns(NIVEL_PRODUCAO_PROXIMO_NIVEL, profissao.getNome());

        if (comunsProximoNivel.isEmpty()) {
            resumo.registraAviso(
                "Trabalho comum de (" + profissao.getNome() + ") nível (" + NIVEL_PRODUCAO_PROXIMO_NIVEL
                    + ") não encontrado"
            );
            return;
        }

        Trabalho trabalhoComum = comunsProximoNivel.get(0);
        int maxProduzivel = calculaMaxProduzivel(trabalhoComum);

        if (maxProduzivel == INSUMO_INDISPONIVEL) {
            resumo.registraAviso(profissao.getNome() + ": catálogo de recursos indisponível");
            return;
        }

        if (maxProduzivel <= 0) {
            enfileiraProducaoDeRecursos(trabalhoComum, resumo);
        }
    }

    private void incluiMelhorados(
        ProfissaoPersonagem profissao,
        int nivelProducao,
        int limiteNaFila,
        ResumoPlanejamento resumo
    ) {
        ArrayList<Trabalho> melhorados =
            trabalhoRepo.recuperaTrabalhosMelhorados(nivelProducao, profissao.getNome());
        if (melhorados.isEmpty()) {
            resumo.registraAviso(
                "Trabalho melhorado de (" + profissao.getNome() + ") nível (" + nivelProducao + ") não encontrado"
            );
            return;
        }

        int[] totais = new int[melhorados.size()];
        int[] paraProduzir = new int[melhorados.size()];
        int totalNaFila = 0;
        Map<String, Integer> comunsDisponiveis = new HashMap<>();

        for (int i = 0; i < melhorados.size(); i++) {
            Trabalho melhorado = melhorados.get(i);
            paraProduzir[i] = producaoRepo.recuperaQuantidadeProducaoParaProduzirPorId(
                idPersonagem,
                melhorado.getId()
            );
            int naFila = paraProduzir[i] + producaoRepo.recuperaQuantidadeProducaoProduzindoPorId(
                idPersonagem,
                melhorado.getId()
            );
            totalNaFila += naFila;
            totais[i] = naFila + quantidadeEmEstoque(melhorado.getId());

            for (String idComum : melhorado.getListaTrabalhosNecessarios()) {
                comunsDisponiveis.computeIfAbsent(idComum, this::quantidadeEmEstoque);
            }
        }

        for (int i = 0; i < melhorados.size(); i++) {
            for (String idComum : melhorados.get(i).getListaTrabalhosNecessarios()) {
                comunsDisponiveis.merge(idComum, -paraProduzir[i], Integer::sum);
            }
        }

        int faltante = limiteNaFila - totalNaFila;
        String licenca = licencaPara(profissao);

        while (faltante > 0) {
            int escolhido = -1;
            for (int i = 0; i < melhorados.size(); i++) {
                if (!temComunsDisponiveis(melhorados.get(i), comunsDisponiveis)) continue;
                if (escolhido == -1 || totais[i] < totais[escolhido]) escolhido = i;
            }
            if (escolhido == -1) {
                resumo.registraAviso(
                    "Itens comuns insuficientes ou não encontrados no estoque para produzir melhorados de ("
                        + profissao.getNome() + ") nível (" + nivelProducao + ")"
                );
                return;
            }

            Trabalho melhorado = melhorados.get(escolhido);
            for (String idComum : melhorado.getListaTrabalhosNecessarios()) {
                comunsDisponiveis.merge(idComum, -1, Integer::sum);
            }

            TrabalhoProducao nova = new TrabalhoProducao();
            nova.setIdTrabalho(melhorado.getId());
            nova.setExperiencia(melhorado.getExperiencia());
            nova.setTipoLicenca(licenca);

            if (gravaProducao(nova)) {
                resumo.registraAdicionado();
            } else {
                resumo.registraAviso(profissao.getNome() + ": produção de '" + melhorado.getNome() + "' inválida");
            }

            totais[escolhido]++;
            faltante--;
        }
    }

    private boolean temComunsDisponiveis(Trabalho melhorado, Map<String, Integer> comunsDisponiveis) {
        List<String> necessarios = melhorado.getListaTrabalhosNecessarios();
        if (necessarios.isEmpty()) return false;

        for (String idComum : necessarios) {
            if (comunsDisponiveis.getOrDefault(idComum, 0) < 1) return false;
        }
        return true;
    }

    private void incluiComuns(
        ProfissaoPersonagem profissao,
        ArrayList<Trabalho> trabalhosComuns,
        ResumoPlanejamento resumo
    ) {
        int nivelProducao = profissao.getNivelProducao();

        // A fila decide quanto falta produzir; o estoque só entra em totais[] para balancear
        // qual trabalho produzir (o de menor estoque + fila).
        int[] totais = new int[trabalhosComuns.size()];
        int totalNaFila = 0;
        for (int i = 0; i < trabalhosComuns.size(); i++) {
            Trabalho trabalho = trabalhosComuns.get(i);
            int naFila = quantidadeNaFila(trabalho);
            totalNaFila += naFila;
            totais[i] = naFila + quantidadeEmEstoque(trabalho);
        }

        int faltante = META_POR_TRABALHO_COMUM * trabalhosComuns.size() - totalNaFila;
        if (faltante <= 0) return;

        if (nivelProducao != 1) {
            Trabalho trabalhoComum = trabalhosComuns.get(0);
            int maxProduzivel = calculaMaxProduzivel(trabalhoComum);

            if (maxProduzivel == INSUMO_INDISPONIVEL) {
                resumo.registraAviso(profissao.getNome() + ": catálogo de recursos indisponível");
                return;
            }

            if (maxProduzivel <= 0) {
                enfileiraProducaoDeRecursos(trabalhoComum, resumo);
                resumo.registraAguardandoInsumo(profissao.getNome());
                return;
            }

            faltante = Math.min(faltante, maxProduzivel);
        }

        String licenca = licencaPara(profissao);

        // Sempre no trabalho de menor total (estoque + fila); o empate segue a ordem da consulta.
        while (faltante > 0) {
            int escolhido = 0;
            for (int i = 1; i < totais.length; i++) {
                if (totais[i] < totais[escolhido]) escolhido = i;
            }

            Trabalho trabalho = trabalhosComuns.get(escolhido);
            TrabalhoProducao nova = new TrabalhoProducao();
            nova.setIdTrabalho(trabalho.getId());
            nova.setExperiencia(trabalho.getExperiencia());
            nova.setTipoLicenca(licenca);

            if (gravaProducao(nova)) {
                resumo.registraAdicionado();
            } else {
                resumo.registraAviso(profissao.getNome() + ": produção de '" + trabalho.getNome() + "' inválida");
            }

            totais[escolhido]++;
            faltante--;
        }
    }

    private int quantidadeEmEstoque(Trabalho trabalho) {
        return quantidadeEmEstoque(trabalho.getId());
    }

    private int quantidadeEmEstoque(String idTrabalho) {
        TrabalhoEstoque emEstoque = estoqueRepo.recuperaTrabalhoPorId(idPersonagem, idTrabalho);
        return emEstoque == null ? 0 : emEstoque.getQuantidade();
    }

    private int quantidadeNaFila(Trabalho trabalho) {
        return producaoRepo.recuperaQuantidadeProducaoParaProduzirPorId(idPersonagem, trabalho.getId())
            + producaoRepo.recuperaQuantidadeProducaoProduzindoPorId(idPersonagem, trabalho.getId());
    }

    // Quantas produções comuns o estoque de recursos comporta. Recurso sem registro no estoque
    // conta como 0 (antes era ignorado e liberava a produção sem insumo).
    private int calculaMaxProduzivel(Trabalho trabalhoComum) {
        int nivel = trabalhoComum.getNivel();

        Profissao profissaoEnum = Profissao.fromKey(trabalhoComum.getProfissao());
        if (profissaoEnum == null) return INSUMO_INDISPONIVEL;

        Map<Recurso, Integer> recursos = CatalogoRecursos.getCatalogo().get(profissaoEnum);
        if (recursos == null || recursos.isEmpty()) return INSUMO_INDISPONIVEL;

        List<Map.Entry<Recurso, Integer>> lista = new ArrayList<>(recursos.entrySet());

        int offset = (nivel >= 16) ? 3 : 0;
        if (lista.size() < offset + 3) return INSUMO_INDISPONIVEL;

        // Mesma regra do consumo real (ConsumoMateriaisService) e do PricingService: cada trabalho
        // gasta a quantidade máxima do nível, +2 no 1º recurso e +1 no 2º do conjunto.
        int base = trabalhoComum.recuperaQuantidadeMaximaRecursos(context);
        int[] quantidadesBase = { base + 2, base + 1, base };

        int maxProduzivel = Integer.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            Recurso recurso = lista.get(offset + i).getKey();
            Trabalho recursoProducao = trabalhoRepo.recuperaTrabalhoPorNome(
                recurso.getKey(),
                trabalhoComum.getProfissao()
            );
            if (recursoProducao == null) continue;

            TrabalhoEstoque recursoEstoque = estoqueRepo.recuperaTrabalhoPorId(idPersonagem, recursoProducao.getId());
            int emEstoque = recursoEstoque == null ? 0 : recursoEstoque.getQuantidade();

            maxProduzivel = Math.min(maxProduzivel, emEstoque / Math.max(quantidadesBase[i], 1));
        }

        return maxProduzivel;
    }

    private void enfileiraProducaoDeRecursos(Trabalho trabalhoComum, ResumoPlanejamento resumo) {
        Trabalho producaoEmMassaRecursos = trabalhoRepo.recuperaTrabalhoProducaoRecursos(trabalhoComum);
        if (producaoEmMassaRecursos == null) return;

        int quantidadeEmMassa = producaoRepo.recuperaQuantidadeProducaoParaProduzirPorId(
            idPersonagem,
            producaoEmMassaRecursos.getId()
        );
        if (quantidadeEmMassa != 0) return;

        TrabalhoProducao novaProducao = new TrabalhoProducao();
        novaProducao.setIdTrabalho(producaoEmMassaRecursos.getId());
        novaProducao.setExperiencia(producaoEmMassaRecursos.getExperiencia());
        novaProducao.setTipoLicenca(context.getString(R.string.licencaAprendiz));

        if (gravaProducao(novaProducao)) {
            resumo.registraAdicionado();
        }
    }

    // Grava e acompanha o resultado: uma falha assíncrona é repassada ao ouvinte.
    private boolean gravaProducao(TrabalhoProducao producao) {
        if (producao.getIdTrabalho() == null || producao.getIdTrabalho().isEmpty()) return false;

        LiveData<Resource<Void>> resultado = producaoRepo.insereTrabalhoProducao(producao, idPersonagem);

        if (resultado != null && Looper.myLooper() == Looper.getMainLooper()) {
            resultado.observeForever(new Observer<Resource<Void>>() {
                @Override
                public void onChanged(Resource<Void> recurso) {
                    resultado.removeObserver(this);
                    if (recurso != null && recurso.getErro() != null && ouvinteFalhaGravacao != null) {
                        ouvinteFalhaGravacao.accept(recurso.getErro());
                    }
                }
            });
        }

        return true;
    }

    public void incluirRaro(String idTrabalho) {
        Trabalho trabalho = trabalhoRepo.recuperaTrabalhoPorIdTrabalhoNecessario(idTrabalho);

        if (trabalho == null) {
            avisa(context.getString(R.string.avisoRaroNaoEncontrado));
            return;
        }

        ProfissaoPersonagem profissao = profissaoPersonagemRepo.recuperaProfissaoPorNome(
            idPersonagem,
            trabalho.getProfissao()
        );

        if (profissao == null) {
            avisa(context.getString(R.string.avisoRaroSemProfissao, trabalho.getNome()));
            return;
        }

        String licenca = profissao.getNivel() == 28 ?
            context.getString(R.string.licencaMestre) :
            context.getString(R.string.licencaIniciante);

        TrabalhoProducao producao = new TrabalhoProducao();
        producao.setIdTrabalho(trabalho.getId());
        producao.setExperiencia(trabalho.getExperiencia());
        producao.setTipoLicenca(licenca);

        gravaProducao(producao);
    }

    private void avisa(String mensagem) {
        if (ouvinteAviso != null) ouvinteAviso.accept(mensagem);
    }
}
