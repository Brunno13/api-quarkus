# Guia de desenvolvimento da API Quarkus

Este projeto é um backend Kotlin com Quarkus, reutilizável por fork. Cada fork deve
poder escolher sua identidade, banco, chaves e infraestrutura de entrega.

## Retomada e escopo

- Converse em português com o responsável pelo projeto. Mantenha o README, os
  exemplos públicos, os identificadores e as mensagens de commit em inglês.
- Comece com uma inspeção de leitura. Confira `git status -sb`, `git log -1`, o
  README e os arquivos e testes da funcionalidade. Preserve alterações locais.
- No Gitea de origem autorizado, consulte a Wiki do projeto antes de planejar:
  `Home`, `Roadmap`, `Historico-de-Implementacao`, `Base-de-Conhecimento`,
  `Metodologia-de-Desenvolvimento` e `Guia-Geral-de-Wikis-de-Projetos` (versão
  vigente; a v1.1.0 introduziu métricas de duração). Use a cópia
  local sincronizada ou os endpoints `/api/v1/repos/{owner}/{repo}/wiki/pages`
  e `/api/v1/repos/{owner}/{repo}/wiki/page/{pageName}` (conteúdo `content_base64`).
  A Wiki é a fonte oficial
  da documentação operacional privada; não copie seu conteúdo para este repositório.
  Em forks sem Wiki, use a documentação equivalente indicada pelo responsável.
  Se a fonte esperada estiver inacessível, informe o bloqueio; não presuma seu conteúdo.
- Confira o checkpoint mais recente disponível. Diferencie decisões vigentes de
  propostas históricas. Se houver divergência, descreva o comportamento observado
  no código, na issue e na CI. A Wiki complementa estas instruções, sem ampliar
  a autorização de escrita.
- Execute a etapa combinada em mudanças pequenas. Discuta decisões de arquitetura,
  novas dependências relevantes e mudanças de contrato antes de implementá-las.
  Siga as decisões já aprovadas sem pedir a mesma confirmação novamente.
- Mantenha detalhes da infraestrutura privada e o histórico de operação na base
  de conhecimento privada. Documente no repositório o que se aplica aos forks.

## Início de cada fase

### Planejamento

1. Leia a issue e seus comentários pela API do Gitea local antes de planejar a
   implementação. Identifique o repositório por `git remote get-url origin` e
   confirme a origem HTTPS da API na metodologia autorizada (a porta SSH não é
   a porta da API).
   Consulte `GET /api/v1/repos/{owner}/{repo}/issues/{index}` e o respectivo
   endpoint `/comments`. Se o número for desconhecido, localize a fase pelo
   título na lista de issues do repositório.
2. Revise a descrição inteira, os comentários e o código. Antes de desenvolver,
   atualize a issue quando necessário e inclua critérios de aceite verificáveis
   para o escopo combinado. Preserve os vínculos, as marcações já concluídas e
   as mudanças de outros autores. Releia a issue salva e confirme a revisão.
3. A chave do projeto no Kaneo mudou de `API` para `AQK`. Mantenha o número
   da tarefa ao ler referências antigas. Por exemplo, a issue Gitea #7 da fase
   2.17 corresponde a `AQK-6` (antes `API-6`). Nunca deduza a chave pelo número
   da issue. Durante o planejamento, mantenha a branch atual e não abra PR.

### Início do desenvolvimento

1. Quando o desenvolvimento da fase for autorizado, preserve o trabalho local
   e parta da `main` sincronizada com `origin/main` por avanço direto
   (`git pull --ff-only origin main` na `main`).
2. Use a chave do Kaneo em minúsculas como primeiro segmento, seguida de uma
   descrição curta em inglês com hífens. Exemplos do projeto incluem
   `aqk-17-security-opengrep-trivy`, `aqk-16-quality-architecture-cpd`,
   `aqk-15-security-gitleaks` e `aqk-5-quality-gate`.
3. Confira se a branch já existe localmente ou no remoto. Se existir, retome-a
   com o rastreamento correto. Para uma branch nova, execute
   `git switch -c <branch>` e logo em seguida `git push --set-upstream origin <branch>`
   antes da primeira alteração da fase. Essa publicação inicial da branch,
   ainda no SHA da `main`, faz parte do início autorizado do desenvolvimento.
4. Verifique o rastreamento com `git status -sb` e compare `git rev-parse HEAD`
   com `git ls-remote origin refs/heads/<branch>`. Confira também a label da
   issue conforme a tabela abaixo.

### Validação das fases do Kaneo pelo Gitea

Consulte o campo `labels[].name` da issue pela API do Gitea após cada evento.
O Kaneo sincroniza essas labels. A conferência dispensa acesso direto ao quadro.

| Evento | Fase no Kaneo | Label esperada na issue |
|---|---|---|
| Publicação da branch | In Progress | `status:in-progress` |
| Abertura do PR | In Review | `status:in-review` |
| Novo push na branch com PR aberto | In Progress | `status:in-progress` |
| Aprovação do PR | Done | `status:done` |

Considere o evento mais recente. Após novos commits, o Kaneo retorna o cartão
e a label para In Progress mesmo com o PR aberto. Esse retorno é esperado.
Após o merge, confirme `status:done` na issue e verifique o merge no Gitea
separadamente. A label, por si só, não comprova que o código entrou na `main`.

Se a label ainda não mudou, aguarde brevemente e consulte novamente. Registre a
label observada. Se estiver ausente, divergente ou houver fases conflitantes,
confira a chave e o vínculo e informe a pendência. Não altere labels manualmente
para simular a transição. O estado aberto ou fechado da issue, por si só, não
confirma a fase no Kaneo.

## Encerramento documental e métricas de workflow

- Siga a estrutura e o checklist de encerramento do Guia Geral de Wikis de
  Projetos. A Home resume a última fase concluída; o Roadmap registra o plano,
  o estado e os comparativos; o Histórico preserva decisões, tentativas,
  incidentes e evidências; a Base registra fatos vigentes e a Metodologia,
  as regras de trabalho. Não duplique o histórico na Home.
- Quando houver histórico confiável, confirme a associação entre a fase e a
  tarefa do Kaneo. Consulte métricas auditadas por canal autorizado ou solicite
  o resultado ao responsável. Registre fonte e data da auditoria. Não deduza
  tempos pelo número da issue, pela data do commit ou pelo total arredondado
  da interface. Distinga fechamento da tarefa e conclusão integral da fase.
- Registre seis campos no Roadmap e no Histórico: tempo em desenvolvimento,
  em revisão, contabilizado, em pausa, intermediário em estado final e Cycle
  Time. In Progress e In Review compõem o tempo contabilizado; To Do/Paused
  após o primeiro início e Done intermediário não compõem esse total, mas
  integram o Cycle Time até o Done final. Exclua a espera anterior ao início.
  Use timestamps originais e arredonde somente na apresentação. Preserve
  checkpoints anteriores ao atualizar métricas de tarefas reabertas.
- Na Home, informe somente o tempo contabilizado e o Cycle Time da última
  fase, quando disponíveis. Mantenha o comparativo consolidado no Roadmap.
  A soma de durações pode incluir intervalos simultâneos; não representa
  duração cronológica do projeto nem horas efetivamente trabalhadas.
- Não invente métricas: campos sem evidência ficam vazios e zero só quando
  comprovado. Registre eventual pendência documental sem bloquear merge,
  release, deploy ou encerramento técnico por falta de métricas, salvo critério
  de aceite explícito previamente aprovado. Não force transições nem exija
  vínculo de toda atividade técnica a uma tarefa para produzir métricas.
- A automação de apontamentos pertence à infraestrutura. Não execute, altere
  ou administre o Time Tracker, não acesse suas credenciais e não crie, edite
  ou apague Time Entries para ajustar métricas. Preserve registros manuais.
  Em forks, siga o processo equivalente autorizado, se existente. A consulta
  e atualização documental não ampliam permissões de escrita.

## Arquitetura e segurança

- Organize por funcionalidade em `src/main/kotlin`. Espelhe a estrutura em
  `src/test/kotlin`. Prefira injeção por construtor e contratos explícitos.
- Em `api` e `cli`, trate entrada, saída e mapeamento. Em `application`, coordene
  casos de uso. Mantenha `domain` independente de frameworks e persistência.
  Implemente os adaptadores técnicos em `infrastructure`.
- Preserve as fronteiras de `ArchitectureRulesTest.kt`. A feature `users` é
  independente de `auth`. Em `auth`, use os contratos de `users` sem importar
  seus adaptadores. Reserve `shared` para responsabilidades transversais.
- Isole o login simulado em `dev` e `test`. Em `prod`, preserve autenticação
  persistida, autorização por papel e limitação de tentativas antes do BCrypt.
  Mantenha a criação do primeiro ADMIN na CLI separada, sem HTTP.
- Nunca exponha senhas, tokens, chaves ou URIs com credenciais em logs, exemplos,
  diffs ou relatórios. Ao alterar configuração, confira `application.properties`,
  os produtores CDI, `.env.example` e o README em conjunto.
- Ao substituir um componente de segurança do framework, documente quais
  políticas o adaptador preserva, quais exclui intencionalmente e quais são
  incompatíveis. Se uma exigência de segurança configurada não puder ser
  atendida, rejeite a configuração ou a operação. Teste cada restrição
  adicional com casos de aceitação e rejeição, inclusive na rotação de chaves
  quando aplicável.
- Registre mudanças de índices em migrações versionadas em `db/migrations`.
  Teste a reaplicação e os cenários de erro em bancos descartáveis.

## Validação

Use o Gradle Wrapper com Java 21. Para mudanças de código, execute primeiro os
testes focados e depois a verificação completa sem banco real.

```powershell
.\gradlew.bat clean spotlessKotlinCheck check --console=plain
```

Em Linux ou macOS, use `./gradlew`. Para alterações apenas em documentação e
exemplos, confira nomes, valores, comandos e o diff contra as fontes do projeto.

- Execute Spotless explicitamente. O `check` inclui Detekt, testes com ArchUnit,
  JaCoCo e PMD CPD. Consulte `build.gradle.kts` para os limites vigentes.
  Evite reformatação fora do escopo, supressões amplas e redução dos limites.
- Para persistência, execute `mongoIntegrationTest` separadamente com
  `MONGODB_URI` isolada, `MONGODB_DATABASE` com prefixo `api_quarkus_it_` e as
  migrações exigidas pela suíte. Nunca use dados reais nesses testes.
- Registre separadamente os resultados de integração MongoDB, E2E HTTP,
  `quarkusBuild`, Native Image e scanners externos. O `check` não os comprova.
- Ao mudar um controle de qualidade, demonstre aprovação, rejeição de uma
  regressão controlada e nova aprovação. Retire a regressão antes do merge.

### Regressões e contratos de segurança

- Ao corrigir um defeito, reproduza a falha na revisão original e confirme a
  correção com o mesmo teste e as mesmas asserções. Use uma cópia isolada para
  preservar o trabalho local. Se a reprodução for inviável, registre o limite.
- Quando a documentação divergir do comportamento, confira a implementação da
  versão resolvida pelo Gradle. Demonstre o efeito da propriedade no artefato
  em execução com o perfil relevante, comparando os resultados com e sem ela.
- Nos testes HTTP, verifique status, corpo e cabeçalhos de segurança em sucesso
  e erro. No login, confira `Cache-Control: no-store`, `Pragma: no-cache` e
  `Retry-After` no 429. Verifique se erros e logs omitem dados internos.
  Teste o mapper diretamente e separe esse resultado do ensaio HTTP, pois o
  framework pode rejeitar a requisição antes de chamar o recurso.
- Reutilize ambientes isolados e procedimentos já homologados. Antes da
  limpeza, preserve evidências sem segredos. Distinga falhas do produto,
  do script e do ambiente. Identifique os cenários que ficaram sem execução.

## Identidade técnica e credenciais

- Use a identidade de desenvolvimento delegada, sem administração, conforme a
  metodologia privada. Prefira Git por SSH com chave própria por dispositivo e
  REST com PAT técnico de escopo mínimo no armazenamento seguro do sistema.
  Confirme o servidor, repositório, identidade autenticada e permissões antes de
  escrever. Use o procedimento homologado na Wiki; não registre o PAT em texto.
- Acesso persistente não é autorização irrestrita. Nunca use credenciais pessoais
  administrativas, de publicação ou de outros agentes. Se a identidade técnica
  estiver indisponível, interrompa a operação autenticada e solicite ao responsável
  o procedimento supervisionado previsto na Wiki, sem expor nem persistir segredos.
  Não altere remotos ou proteções sem autorização.
- Acesso SSH e sudo a executores ou hosts privados exige autorização específica e
  autenticação interativa mascarada, sem salvar senhas em arquivos, logs, histórico
  ou transcrições. Não automatize nem reutilize essas credenciais.
- A conta técnica pode implementar, testar, publicar branches e criar/atualizar
  issues e PRs dentro do escopo autorizado. Aprovação obrigatória, merge, regras
  da branch protegida e tags/releases são decisões humanas. Uma revisão técnica
  de terceiros não substitui a aprovação humana. Nunca aprove a própria PR ou
  tente contornar proteções, checks ou restrições de credenciais.

## Git e homologação

- Preserve o histórico e a proteção da `main`. Referencie a chave do Kaneo
  no PR e relacione os critérios de aceite às evidências de teste.
- Revise `git status --short`, `git diff` e `git diff --check`, incluindo a
  revisão dos arquivos novos. Se houver commit autorizado, selecione os arquivos
  explicitamente e confira `git diff --cached` e `git diff --cached --check`.
- Separe commits por intenção. A publicação inicial da branch não autoriza
  commits, pushes de alterações, abertura de PR, merge, deploy ou operações
  destrutivas. Para essas ações, siga a autorização do responsável.
- Antes do merge, inclua uma revisão independente do diff e dos contratos de
  segurança, mesmo com todos os checks aprovados. Ao preparar ou atualizar o
  PR, relacione os achados às correções e aos testes correspondentes.
  Mantenha a decisão de aprovação com o responsável. Verifique os checks reais
  do Woodpecker por SHA, evento e execução, não apenas os status do Gitea.
  Após novo push, revise o novo SHA; não reutilize uma
  aprovação obsoleta.
- Vincule cada evidência ao SHA testado. Após novo push, confira o HEAD e a
  base do PR no Gitea e os checks obrigatórios do novo SHA no Woodpecker.
  Identifique os resultados reaproveitados de revisões anteriores. Depois do
  merge, confira separadamente o SHA da `main`, a sincronização e a CI de push.
- Ao entregar, resuma as alterações, as verificações executadas, as limitações
  e o próximo passo. Deixe a homologação com o responsável. Ao registrar um
  checkpoint, identifique a revisão e diferencie evidências locais, resultados
  da CI e confirmações do responsável. Atualize a Wiki privada somente quando
  autorizado, preservando seu histórico e confirmando os bytes publicados.
  Mantenha a cópia de continuidade indicada pelo responsável sincronizada.
