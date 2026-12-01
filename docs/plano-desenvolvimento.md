# Plano de Desenvolvimento e Acompanhamento — NyFusion Mobile

> **Projeto:** `FusionMonitorApp` (`br.com.nyfari.fusionmonitorapp`)  
> **Identidade Visual:** **NyFusion Mobile**  
> **Protocolo alvo:** [protocolo-mobile-v1.md](./protocolo-mobile-v1.md) (`protocol = 1`, `schema = 1`, QR `v = 1`)  
> **Referência oficial de UI / Layout:** [nyfusion-mobile.html](./nyfusion-mobile.html) (complementado por [especificacao-ui-visual.md](./especificacao-ui-visual.md))  
> **Compatibilidade mínima:** Android 4.2 Jelly Bean (`minSdk = 17`) · `targetSdk = 36` · `multiDexEnabled = true`  
> **Rastreamento:** Local neste documento (atualizado a cada fase concluída)

---

## 1. Decisões Arquiteturais Consolidadas

| Tema | Decisão Aprovada | Motivo Técnico |
|---|---|---|
| **Compatibilidade** | `minSdk = 17` (Android 4.2+) | Reaproveitamento de celulares/tablets antigos como painel dedicado de mesa. |
| **UI Toolkit** | XML Views + `ViewBinding` + `Material 1.10.0` + Custom `Canvas` Views | Compatível com API 17 e leve para Dalvik/hardware antigo a até 2 Hz (500 ms). |
| **JSON** | `org.json` nativo no APK + `org.json:json` em `testImplementation` | Zero sobrecarga no limite de 64k métodos Dalvik, parse tolerante a campos desconhecidos e testes JVM rápidos. |
| **WebSocket** | `org.java-websocket:Java-WebSocket` (Fase 2) | Pure Java, API 17+, RFC 6455, subprotocolo `nyfm.v1`, códigos de fechamento `4400–4429`. |
| **mDNS / DNS-SD** | `org.jmdns:jmdns` + `WifiManager.MulticastLock` (Fase 3) | Lê TXT records (`app=nyfm`, `id`, `hosts`, `proto`, `schema`) uniformemente desde a API 17 (`NsdManager.getAttributes()` só existe na API 21+). |
| **QR Code** | ZXing offline compatível com API 17 + PIN/Manual de primeira classe (Fase 3) | Não depende de CameraX/ML Kit (API 21+) nem Google Play Services. |
| **Armazenamento Seguro** | `CredentialStore` por `serverId` + bloqueio de backup do Android (Fase 2) | Keystore AES-GCM (API 23+), RSA-wrap (API 18–22), fallback documentado `MODE_PRIVATE` (API 17). |
| **Tráfego LAN** | `network_security_config.xml` permitindo `ws://` + validação de host LAN no cliente | Obrigatório para Android 9+ (`cleartextTrafficPermitted`), respeitando escopo LAN do protocolo (§2). |
| **Qualidade** | TDD (Red → Green → Refactor) na camada de domínio/protocolo/sessão | Meta de ≥ 80% de cobertura nos fluxos críticos, 0 segredos em logs/backups. |

---

## 2. Arquitetura de Pacotes

```text
br.com.nyfari.fusionmonitorapp/
├── protocol/   # Modelos v1, constantes de erro/close, ProtocolCodec (JSON), QrPayloadParser, PinSanitizer
├── history/    # MetricsHistoryBuffer (buffers circulares de primitivas, reset por seq, cálculo 1% low)
├── transport/  # Interface WebSocketTransport, validação LAN, JavaWebSocketTransport (Fase 2)
├── session/    # ConnectionState, SessionManager, reconexão com backoff+jitter, watchdog (Fase 2)
├── storage/    # CredentialStore por serverId, PreferencesStore (Fase 2)
├── discovery/  # Descoberta mDNS _nyfusion._tcp (JmDNS) e priorização de hosts (Fase 3)
└── ui/         # Telas: Meus PCs, Pareamento (QR/PIN/Manual), Dashboard (Retrato + Painel de Mesa), Configurações (Fases 3–5)
```

---

## 3. Backlog Local e Acompanhamento por Fase

### Fase 1 — Fundação do Projeto e Camada de Protocolo (JVM Pura) — ✅ Concluída
- [x] Configurar `ViewBinding`, `app_name = NyFusion Mobile`, `MultiDexApplication` no manifest, `network_security_config.xml` e bloqueio de backup de credenciais (`allowBackup="false"` / regras explícitas).
- [x] Adicionar permissões LAN/Wi-Fi/multicast no `AndroidManifest.xml`.
- [x] Implementar modelos imutáveis do protocolo v1 (`ServerHello`, `AuthOk`, `MetricsSnapshot`, `CpuMetrics`, `GpuMetrics`, `MemoryMetrics`, `FrameMetrics`, `ProtocolError`, `QrPayload`, mensagens recebidas/enviadas).
- [x] Implementar `ProtocolCodec` (parse tolerante a campos/tipos desconhecidos, distinção `null` vs `0`, todos os números como `Double` exceto inteiros do contrato, serialização de `hello`, `pair`, `auth`, `setInterval`, `getSnapshot`, `ping`, `unpair`).
- [x] Implementar `QrPayloadParser` (validação `app="nyfm"`, `v=1`, `exp`, lista de `hosts`) e `PinSanitizer` (6 dígitos com remoção de espaços e preservação de zeros à esquerda).
- [x] Implementar `MetricsHistoryBuffer` (buffers circulares sem alocação para gráficos, detecção de queda de `seq`, cálculo seguro de `1% low FPS = 1000 / frameTimeP99Ms`).
- [x] Criar suíte completa de testes unitários JUnit 4 (incluindo o JSON real da §10.6).

### Fase 2 — Transporte WebSocket, Máquina de Estados e Armazenamento Seguro — ✅ Concluída
- [x] Integrar `Java-WebSocket` (subprotocolo `nyfm.v1`, validação de endereços LAN/privados, timeout 2,5 s por host e fallback na fila `hosts`).
- [x] Implementar `SessionManager` (ciclo `CONNECTED → AUTHENTICATED → CLOSED`, validação obrigatória de `hello.serverId`, `pair`/`auth`, `setInterval` efetivo, `intervalChanged`, `getSnapshot`, `ping`/`pong`).
- [x] Implementar política de reconexão: backoff exponencial (`1, 2, 4, 8, 15, 30 s` com ±20% jitter), watchdog de dados velhos (`3 × intervalMs + 2 s` → `ping` → 5 s) e bloqueio de reconexão em `4401`, `4403`, `4406`, `4409`.
- [x] Implementar `CredentialStore` seguro por `serverId` (Keystore API 18+/23+ e fallback API 17) e `AppPreferences`.
- [x] Validar com transporte WebSocket fake em JUnit reproduzindo os cenários críticos da §18.

### Fase 3 — Descoberta na LAN (mDNS) e Fluxos de Pareamento (QR / PIN / Manual) — ✅ Concluída (validação em LAN pendente)
- [x] Integrar `JmDNS` + `WifiManager.MulticastLock` para `_nyfusion._tcp.local.` com filtro `app=nyfm` e prioridade do TXT `hosts`.
- [x] Construir tela inicial **Meus PCs** (PCs pareados salvos + PCs descobertos na rede).
- [x] Construir fluxo **Adicionar PC**: leitor de QR Code offline (`QrScannerActivity` com `ZXing core` API 17+), entrada de PIN 6 dígitos, conexão manual `IP:porta` e edição do `deviceName`.
- [x] Tratar mensagens amigáveis para `PAIRING_CLOSED`, `PAIRING_FAILED`, QR expirado, versão incompatível e dicas de firewall/rede privada.

### Fase 4 — Dashboard de Métricas em Tempo Real e Gráficos Leves (Fiel a `docs/nyfusion-mobile.html`) — ✅ Implementada
- [x] Implementar tokens visuais oficiais (`#0B0E14`, `#131822`, `#1B2230`, `#263042`, acentos CPU `#38BDF8`, GPU `#34D399`, RAM `#A78BFA`, FPS `#F59E0B`, alerta `#F97316` ≥ 75°C e crítico `#EF4444` ≥ 85°C) e cartões com barra lateral `3dp`.
- [ ] Embarcar arquivos TTF opcionais das fontes **Oxanium** e **Manrope** em `res/font/` (atualmente usando família sans-serif do sistema compatível com API 17+).
- [x] Implementar adaptação automática de layout conforme `frame.active` (jogo em execução vs. sem jogo) em **ambas as orientações**:
  - **Paisagem com jogo:** coluna esquerda (`1.25fr`) dedicada ao cartão **FRAME/FPS** em altura total + coluna direita (`1fr`) com **GPU / CPU / RAM** empilhados.
  - **Paisagem sem jogo:** cartão **FRAME/FPS** oculto automaticamente (`GONE`), layout reorganizado em **3 colunas iguais** (`GPU | CPU | RAM`) com números maiores e gráficos expandidos, e status de captura exibido na barra superior.
  - **Retrato com jogo:** pilha vertical (`FRAME → GPU → CPU → RAM`) com barra superior fixa, rolagem segura em telas curtas e ocultação da pill `presentMode` em larguras < 480dp.
  - **Retrato sem jogo:** cartão **FRAME/FPS** oculto automaticamente (`GONE`), expandindo `GPU / CPU / RAM` em 3 linhas equilibradas.
- [x] Construir componentes leves em `Canvas`: `SparklineView` (linha+área sem alocação por frame), `ThreadBarsView` (equalizador `perThread`) e `RoundedProgressBarView`.
- [x] Garantir regras de sensores: ocultar temperatura/potência da CPU quando `null` (sem deixar lacunas), alternar rótulo da ventoinha GPU entre `Zero-RPM` (`0 RPM`) e `ventoinha` (ocultando se `null`), e exibir `hardwareValid=false` em estado de carregamento.
- [x] Implementar barra superior (`PC`, dot de status, latência RTT, chip de intervalo efetivo `intervalsMs` + diálogo rápido) e banner de reconexão/dados desatualizados (opacidade reduzida do grid).

### Fase 5 — Experiência Dedicada (24/7), Ciclo de Vida e Release — 🚧 Quase concluída
- [x] Implementar **Modo Ambiente** (tela preta `#000000` com relógio grande e resumo discreto `CPU · GPU · RAM` ativado após 2 min sem jogo ou manualmente, saindo ao tocar na tela ou ao detectar jogo).
- [x] Implementar proteção contra **burn-in** com deslocamento suave de `±2px` a cada 60 s no container principal e no Modo Ambiente.
- [x] Implementar "Manter tela ligada" (`FLAG_KEEP_SCREEN_ON`) e preferência de intervalo.
- [x] Conectar reconexão imediata a eventos de retorno do Wi-Fi, redescoberta mDNS por `serverId` e gerenciamento foreground/background (`getSnapshot` ao retomar; preservação de sessão em rotação de tela).
- [x] Implementar fluxo "Esquecer este PC" (`unpair`) e gerenciamento de múltiplos PCs.
- [x] Configurar regras R8/ProGuard em `app/src/main/keepRules/rules.keep`.
- [ ] Validar em dispositivo real Android 4.2+ e contra `ny_fusion_monitor.exe` na LAN + habilitar/assinar build Release final.
