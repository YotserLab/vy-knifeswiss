# LOGWORK — VYKnifeSwiss

## 2026-11-24 - Especificação Spec-First do domínio WebDrop
- Criada especificação do novo domínio `webdrop` (prefixo `WBD`, regras `WBD-R01` a `WBD-R11`) cobrindo:
  - Servidor HTTP autônomo na porta 8088 com bind no IP Wi-Fi local.
  - Autenticação por PIN aleatório de 4 dígitos (exibido na UI do app e codificado em QR code URL ou entrada manual no navegador).
  - Destino no armazenamento interno em `Download/WebDrop/`.
  - Compartilhamento bidirecional: drag-and-drop / seleção no navegador para upload no telefone, e seleção de arquivos locais no telefone para download na web.
  - Streaming direto em disco com limite de 2 GiB por arquivo.
- Atualizado `spec/spec.yaml` com o domínio `webdrop` e escopo atualizado.
- Atualizado `spec/checklist.yaml` e adicionada tarefa `T14` em `spec/tarefas.yaml`.
- Executado `check.py check --plan` (aprovado com OK) e `check.py report` (SPEC.md gerado).


## 2026-11-24 - Pentest fuzzing do InternalHttpFileServer + fixes
- Review com a skill `offensive-fuzzing` achou 3 problemas médios e 2 baixos no servidor HTTP de cast/chat.
- Criado `scripts/fuzz_http_server.py` (stdlib, 31 casos + modo `--slow`) e harness JVM `FuzzHarnessTest` (Robolectric, ativado por `/tmp/vy_fuzz_enable`) que sobe o server real no host para fuzz via 127.0.0.1.
- Confirmado no arame: métodos com prefixo (GETX, HEADER) executavam GET real; conexões dribladas prendiam threads sem teto.
- Fixes aplicados e revalidados pelo fuzzer:
  - M2: dispatch por método exato (GET/HEAD); métodos inventados agora recebem 405.
  - M1: Semaphore de 32 slots recusa conexão extra + deadline total de 30s no head (anti-slowloris).
  - M3: stream aberto antes dos headers — arquivo removido por cleanupExpired entre check e open retorna 404 em vez de truncar.
- Residual aceitável: requisição LF-only/CR-only segura thread até o deadline de 30s, agora limitado a 32 conexões.


## 2026-11-25 - Especificação Spec-First do domínio EcoScan OBD2
- Realizada entrevista de alinhamento e criada especificação do domínio `ecoscan` (prefixo `ECO`, regras `ECO-R01` a `ECO-R15`) cobrindo:
  - Módulo integrado no VYKnifeSwiss em dark mode com conexão ELM327 Bluetooth ou Modo Simulação explícito (com banner "SIMULAÇÃO" e 3 cenários, isolado de conexões reais).
  - Perfil padrão calibrado para o Renault Sandero Stepway 1.6 16V SCe Flex (marcha lenta ~750 RPM, faixa 650–950 RPM).
  - Validação de pré-condições (bloqueio se > 0 km/h; confirmação explícita com ressalva se ECT < 85°C ou RPM fora de 650–950) e coleta automatizada de 60s a 500ms (PIDs `05, 06, 07, 0B, 0C, 0D, 0E, 11, 14, 42` + DTCs Mode `03`/`07`), abortando se houver queda ou movimento.
  - Motor de cálculos automáticos: Fuel Trim Total, frequência da Sonda Lambda B1S1 (cruzamentos por 0,45V entre <0,2V e >0,7V), MAP em lenta, estabilidade térmica (ECT), carbonização do TBI (TPS) e Score 0–100 ponderado (25/25/20/15/15 menos 15 pts por DTC confirmado ativo, com clamp `0..100`).
  - Integração sob demanda com especialista IA multi-provedor (**Groq**, **Mistral**, **DeepSeek** e **Gemini**) via chave BYOK salva em `SecurePrefs` (Android Keystore) e funcionamento 100% offline sem chave/rede.
  - Relatório persistido no Room cifrado (`NF03`), medidor visual Verde/Amarelo/Vermelho, exportação PDF e comparação "Antes vs Depois".
- Atualizados `spec/spec.yaml` (`NF02`, escopo e lista de domínios), `spec/checklist.yaml` e `spec/tarefas.yaml` (fatias verticais `T15` a `T18`).
- Executado `check.py check --plan` (OK: 15 domínios, 198 regras, 84 itens de checklist) e `check.py report` (`spec/SPEC.md` atualizado).

## 2026-11-25 - Implementação Completa do Módulo EcoScan OBD2 (T15 a T18)
- Implementado módulo completo de diagnóstico de eficiência energética automotiva sob `com.example.ecoscan` e `com.example.ui.screens.obd.EcoScanScreen`:
  - `EcoScanModels.kt` & `EcoScanCalculator.kt`: perfil padrão `SANDERO_16_16V_SCE_FLEX`, validação de pré-condições (`ECO-R03`), cálculo de Fuel Trim Total (`ECO-R06`), contagem de cruzamentos 0,45V e Hz da Sonda Lambda B1S1 (`ECO-R07`), MAP em lenta (`ECO-R08`), estabilidade térmica ECT (`ECO-R09`), carbonização TBI/TPS (`ECO-R10`), Score ponderado `0..100` com desconto de 15 pts por DTC confirmado ativo (`ECO-R11`), serialização JSON em Kotlin puro (`ECO-R13`) e parecer determinístico offline (`ECO-R14`).
  - `EcoScanSimulator.kt`: modo demonstração explícito com 3 cenários (`HEALTHY`, `LEAN_AIR_LEAK_SLOW_O2`, `DIRTY_TBI_OPEN_THERMOSTAT`) (`ECO-R01`).
  - `BluetoothObdManager.pollEcoScanSnapshot()` & `EcoScanCollector.kt`: coleta guiada de 60s a 500ms dos 10 PIDs (`05, 06, 07, 0B, 0C, 0D, 0E, 11, 14, 42`) + DTCs Mode `03`/`07`, abortando com descarte parcial em caso de queda ou movimento (`> 0 km/h`) (`ECO-R04`, `ECO-R05`).
  - `EcoScanAiClient.kt`: integração multi-provedor sob demanda (**Groq**, **Mistral**, **DeepSeek**, **Gemini**) com chaves BYOK em `SecurePrefs` (Android Keystore) e fallback offline (`ECO-R12`, `ECO-R13`, `ECO-R14`).
  - `EcoScanStorage.kt`, `AppDatabase.kt` (v7 SQLCipher), `EcoScanPdfExporter.kt` e `EcoScanScreen.kt`: UI dark mode, medidor visual Verde/Amarelo/Vermelho, cartões por sistema, exportação A4 PDF via `FileProvider` e comparação Antes vs Depois (`ECO-R15`), registrada em `Screen.EcoScan` e `NativePluginRegistry`.
- Validação:
  - `EcoScanSpecTest` (15 testes unitários cobrindo `ECO-R01` a `ECO-R15`): aprovado (`BUILD SUCCESSFUL`).
  - `check.py trace`: zero lacunas nas regras `ECO-R01` a `ECO-R15`.
  - Bump de versão para `1.1.59` (`versionCode=168`) em `version.properties`.

## 2026-11-27 - Correção de Conexão e Discovery na Rede Local do DroidLink
- Diagnóstico:
  - `DroidLinkServerService` fazia bind em `ServerSocket(port)` sem `reuseAddress` e sem endereço IPv4 explícito `0.0.0.0`, além de executar `handleClient` de forma síncrona dentro do loop `accept()` sem `soTimeout` (uma conexão travada bloqueava todo o servidor).
  - `DroidLinkClientViewModel` abria `Socket(host, port)` sem timeout de conexão e enviava `HEARTBEAT` vazio (sem timestamp para cálculo de RTT).
  - `NetworkUtils.getTailscaleIpAddressSync()` tinha fallback genérico `100.*`, podendo confundir CGNAT celular (`rmnet_data`) com IP Tailscale.
  - `5a8d17` estava conectado em hotspot (`10.165.62.x` em `wlan1`) enquanto `RQ8RA07N05Z` estava no Wi-Fi `192.168.7.92`.
- Implementação:
  - `DroidLinkServerService.kt`: bind explícito em `0.0.0.0` com `reuseAddress = true`, `soTimeout = 15s`, despacho assíncrono do `handleClient`, eco de payload no `HEARTBEAT` para RTT real, filtro de `rmnet`/`ccmni` em `resolveLocalIps()`, e `updateFixedKey()` para atualizar senha fixa ao vivo.
  - `DroidLinkDiscovery.kt`: novo protocolo de descoberta na rede local via UDP broadcast + varredura `/24` na porta `8990` e registro Android NSD (`_droidlink._tcp.`).
  - `DroidLinkClientViewModel.kt` & `DroidLinkConnectScreen.kt`: timeout de conexão de `5s`, busca automática e botão **"Procurar"** exibindo card **"Servidores na Rede"** com preenchimento em 1 toque (LAN e Tailscale).
  - `NetworkUtils.kt`: `getTailscaleIpAddressSync()` restrito às interfaces `tailscale`/`tun`.
- Validação:
  - `./gradlew testDebugUnitTest --tests "com.example.spectests.DroidLink*" assembleDebug` → **BUILD SUCCESSFUL**.
  - Bump de versão para `1.1.60` (`versionCode=169`) em `version.properties`.

## 2026-11-27 - Retenção de dados de ferramentas, EcoScan copy-prompt, calendário semana/dia e backup completo
- **Retenção (PROD-R13..R15)**: novo `utils/ToolStateStore.kt` — SharedPreferences `tool_state` com timestamp por entrada (`state_*` + `__ts`), retenção configurável em dias (0 = sempre) com purge lazy no acesso e `clearAll`. `Hp48gCalculatorScreen` persiste pilha RPN, buffer e precisão via `saveHp48g`/`loadHp48g`. `SettingsScreen` ganhou seção "Dados das ferramentas" (chips de retenção + limpar). `tool_state` não está nas exclusões de `backup_rules`/`data_extraction_rules`, então entra no Auto Backup e sobrevive a reinstalação.
- **EcoScan (ECO-R14)**: `EcoScanAiClient.buildExternalPrompt()` monta SYSTEM_PROMPT + JSON de telemetria; quando não há chave BYOK configurada, o card de IA exibe botão "Copiar prompt" para colar em ChatGPT/Gemini web.
- **Calendário (AGD-R01..R04, novo domínio `agenda`)**: `CalendarSectionView` ganhou seletor de visão Mês/Semana/Dia; visão semana = strip de 7 dias com contagem de eventos + nav ◀▶ por semana; visão dia = nav ◀▶ por dia; todas filtram `localCalendarEvents` (prefs `evt_*` + CalendarContract).
- **Backup completo (BAK-R01..R04, novo domínio `backup`)**: `BackupSyncScreen.generateBackupJsonString` estendido para shopping_lists/items, media_playlists/items, obd_sessions/log_entries, ecoscan_reports, tool_state (`ToolStateStore.exportAll`) e history_logs. Restore reinsere via DAOs com remapeamento de FK (`listIdMap`/`plIdMap`/`sessIdMap`), merge ou overwrite; `ObdDao` ganhou `clearSessions`/`clearLogEntries`. Novo launcher `OpenDocument` para restaurar de arquivo .json. Vault/TOTP fora do JSON em claro por design (.vyvault próprio).
- Spec: `spec.yaml` agora com 17 domínios / 210 regras; `check` OK; `trace --strict` com apenas as 11 lacunas WBD-* (planejado). Novos spec tests `AgendaSpecTest` e `BackupSpecTest`.
- Bump `versionName=1.1.61` (versionCode 170). Commits: `23de347` tools, `275e4b9` ecoscan, `18e6eb9` calendar, `32ff84e` backup, i18n + bump.

## 2026-11-27 - Cofre + 2FA no backup unificado (blob cifrado por PIN)
- `BackupSyncScreen` ganhou toggle "Cofre/2FA (cifrado)": na export, `VaultCrypto.decrypt`/`TotpSecretCrypto.decryptSecret` decifram segredos em memória, embalados num JSON interno selado com `encryptBackupPayload` (AES-256-GCM, chave derivada do PIN do cofre) sob a chave `vault_encrypted` — plaintext nunca toca o arquivo.
- Gate `withVaultPinIfNeeded` + `showVaultPinDialog` exige `verifyPin` antes de exportar ou restaurar (3 call-sites de export + botões merge/overwrite do restore quando `vault_encrypted` presente).
- Restore: `decryptBackupPayload` → re-cifra senhas com `VaultCrypto.encrypt` (salt do novo device) e segredos TOTP com `encryptSecret` (KeyStore do novo device); se `!isVaultSetup`, `setupPin` adota o PIN do backup como novo PIN do cofre. Overwrite limpa `vault_entries`/`totp_accounts`.
- Spec: `BAK-R03` reescrita (blob cifrado, não exclusão) + `BAK-R05` nova; testes `BackupSpecTest` atualizados. `check` OK (211 regras), `trace --strict` só com as 11 lacunas WBD. Bump 1.1.62.
