# HANDOFF — VYKnifeSwiss

## Estado atual
- Versão: `1.1.60` (versionCode 169)
- Spec-first ativo: `spec/` com 15 domínios, 198 regras; `check`, `check --plan` verdes; regra por domínio ≤ 15 (`MAX_RULES` do check.py); módulo **EcoScan OBD2** (`ECO-R01` a `ECO-R15`, tarefas T15–T18) implementado e validado com `EcoScanSpecTest`; domínio `webdrop` (WBD-R01 a WBD-R11, tarefa T14) especificado e planejado.
- Suíte: `app/src/test/.../spectests/` cobre toda regra (JVM puro + contratos de fonte); `testDebugUnitTest` verde; `FuzzHarnessTest` (harness manual para `scripts/fuzz_http_server.py`) só roda com `/tmp/vy_fuzz_enable` presente.
- Estrutura: `ui/screens/` por domínio (chat, docs, files, media, network, obd, productivity, security, system, deviceinfo, filemanager); `utils/crypto` + `utils/net`; `specs/` legado em `docs/specs-legacy/`; samples em `samples/`; scripts em `scripts/` e `windows/`.
- Build: `settings.gradle` Groovy é o arquivo efetivo (Gradle o prefere ao `.kts` quando ambos existem); módulo `mesh/` não entra no build — código mesh vive em `:app` (`com.example.mesh`).
- Repositório: `github.com/YotserLab/vy-knifeswiss`, público, branch `main`.
- Regras: bump de versão antes de compilar (`.devin/rules/versao-pump.md`); commits em Conventional Commits (inglês, ≤72 chars).
- Nota: `samples/sample_miniapp/miniapp_private.pem` é chave privada de EXEMPLO (assinatura de miniapps de demonstração) — aceito conscientemente.
