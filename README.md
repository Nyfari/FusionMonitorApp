# NyFusion Mobile (`FusionMonitorApp`)

[![CI](https://github.com/marcos-henrique-tech/FusionMonitorApp/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/marcos-henrique-tech/FusionMonitorApp/actions/workflows/ci.yml) [![CodeQL](https://github.com/marcos-henrique-tech/FusionMonitorApp/actions/workflows/codeql.yml/badge.svg?branch=main)](https://github.com/marcos-henrique-tech/FusionMonitorApp/actions/workflows/codeql.yml) [![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE) [![Status: Alpha](https://img.shields.io/badge/status-alpha-orange)](https://github.com/marcos-henrique-tech/FusionMonitorApp/releases)

**Transforme um celular ou tablet Android em um painel de telemetria de hardware do seu PC.**

[NyFusion Monitor (Desktop)](https://github.com/marcos-henrique-tech/fusion-monitor-cpp) · [Releases Alpha](https://github.com/marcos-henrique-tech/FusionMonitorApp/releases) · [Reportar problema](https://github.com/marcos-henrique-tech/FusionMonitorApp/issues/new/choose) · [Contribuir](CONTRIBUTING.md) · [Segurança](SECURITY.md)

> **Pré-lançamento para testes:** requer o desktop NyFusion e uma rede local confiável. O APK da release Alpha é identificado como não assinado e não deve ser apresentado como pronto para instalação; para testar, compile o projeto e use o APK Debug. Consulte a [revisão de distribuição](docs/release-compliance.md).

Aplicativo Android nativo para monitoramento em tempo real de telemetria de hardware e desempenho de jogos (**CPU, GPU, RAM, FPS e Frametime**) de computadores que executam o **NyFusion Monitor** (desktop), comunicando-se exclusivamente via rede local (**LAN / Wi-Fi**).

Projetado sob o conceito *Dark Hardware Telemetry*, o app funciona tanto em **smartphones modernos (até Android 16 / API 36)** quanto no **reaproveitamento de celulares e tablets antigos (desde Android 4.2 Jelly Bean / API 17)** como painel dedicado de mesa 24/7.

> **Pacote Android:** `br.com.nyfari.fusionmonitorapp`  
> **Versão atual:** `0.12.0-Alpha` (`versionCode = 12`)  
> **Protocolo suportado:** Protocolo Mobile LAN v1 (`protocol = 1`, `schema = 1`, QR `v = 1`, subprotocolo `nyfm.v1`)  
> **Compatibilidade:** Android 4.2+ (`minSdk = 17`) até Android 16 (`targetSdk = 36`, `compileSdk = 36.1`)

---

## Principais Funcionalidades

### Descoberta na LAN e Pareamento
- **Descoberta automática mDNS/DNS-SD híbrida (`_nyfusion._tcp.local.`):** combina sondagem unicast **QU** (`RFC 6762 §5.5`) com varredura periódica e **JmDNS** para localizar PCs na rede local mesmo em roteadores Wi-Fi ou hosts Windows que filtram respostas multicast.
- **Três fluxos de pareamento:**
  1. **QR Code 100% offline** (câmera nativa + `ZXing core`, sem Google Play Services).
  2. **Descoberta mDNS + PIN de 6 dígitos** (aceita entrada com ou sem espaços, preservando zeros à esquerda).
  3. **Conexão manual `IP:porta` + PIN** (suporte completo a tablets e aparelhos sem câmera).
- **Múltiplos PCs salvos:** credenciais indexadas por `serverId` (UUID estável do desktop), sobrevivendo a mudanças de IP por DHCP ou de porta (`47800–47809`).

### Dashboard de Telemetria em Tempo Real (1 PC)
- **Layout responsivo sem ruído:**
  - **Retrato (celular):** pilha vertical fluida (`FRAME → GPU → CPU → RAM`) com expansão de uso por thread lógica da CPU.
  - **Paisagem (Painel de Mesa):** grade sem rolagem otimizada para leitura a distância (60–80 cm).
- **Adaptação automática à detecção de jogo (`frame.active`):** exibe o cartão **FRAME / FPS** (`FPS`, `1% Low = 1000 / frameTimeP99Ms`, `Frametime`, executável, API gráfica e `presentMode`) somente quando há jogo/aplicativo 3D ativo; sem jogo, oculta o cartão automaticamente e expande **GPU / CPU / RAM**.
- **Fidelidade aos sensores reais:** distingue rigorosamente `null` (sensor indisponível — ocultado sem deixar lacunas) de `0` (ex.: `0 RPM` exibido como `Zero-RPM` na GPU), e trata `hardwareValid = false` como estado de carregamento sem gravar zeros artificiais no histórico.
- **Indicadores térmicos dinâmicos:** destaque visual para atenção (`≥ 75 °C`) e crítico (`≥ 85 °C`).
- **Taxa de atualização negociada com o desktop:** `500 ms`, `750 ms`, `1000 ms`, `1500 ms` ou `2000 ms`, refletindo sempre o intervalo efetivo informado pelo servidor (`intervalAck` / `intervalChanged` / `snapshot.intervalMs`).

### Monitoramento Simultâneo Multi-PC (até 3 PCs)
- Monitora **até 3 computadores pareados simultaneamente** (1 linha por PC em retrato; 1 coluna por PC em paisagem).
- **Sessões independentes por `serverId` (`MultiPcSessionPool`):** queda, reconexão ou lentidão em um PC nunca bloqueia os demais.
- **Seleção automática ou manual:** prioriza PCs online ou respeita a seleção explícita do usuário, com desambiguação automática de nomes repetidos (`(1)`, `(2)`).
- **Alternância contínua:** navegar entre o painel individual e o Multi-PC (ou rotacionar a tela) reaproveita as conexões WebSocket já autenticadas.
- **Tela inicial configurável:** permite definir se o app abre na *Lista de PCs*, no *último PC individual* ou diretamente no *Monitor Multi-PC*.

### Experiência de Painel Dedicado (24/7)
- **Tela cheia imersiva adaptativa (API 17–36):** oculta barras do sistema em qualquer versão do Android e respeita recortes de tela (`displayCutout` na API 28+).
- **Manter tela ligada (`FLAG_KEEP_SCREEN_ON`).**
- **Modo Relógio / Ambiente (`#000000`):** ativado manualmente ou automaticamente após 2 minutos sem jogo ativo (suportado tanto no modo 1 PC quanto no Multi-PC), exibindo relógio de alto contraste e resumo discreto de `CPU · GPU · RAM`, saindo ao toque ou ao iniciar um jogo.
- **Proteção contra burn-in:** deslocamento suave de `±2 px` a cada 60 segundos nos painéis e no Modo Relógio.

### Resiliência de Conexão
- **Fallback sequencial de hosts LAN** (`hosts` anunciados antes de `<pc>.local`, evitando IPs de adaptadores virtuais Hyper-V/WSL).
- **Watchdog de dados obsoletos:** após `3 × intervalMs + 2 s` sem snapshots, marca a UI como desatualizada, envia `ping` e reconecta se não houver `pong` em `5 s`.
- **Reconexão com backoff exponencial:** `1 s, 2 s, 4 s, 8 s, 15 s, 30 s` (±20% de jitter), tentativa imediata ao retorno do Wi-Fi e redescoberta mDNS por `serverId`.
- **Parada segura:** não reconecta em loop após falhas terminais (`4401`, `4403`, `4406`, `4409`), limpando credenciais automaticamente quando o dispositivo é revogado no PC.

---

## Arquitetura do Projeto

### Fluxo de Comunicação na LAN

```text
┌──────────── Desktop (NyFusion Monitor) ─────────────┐          ┌────────── NyFusion Mobile (Android) ───────────┐
│ MonitorRuntime ── Hardware + FPS (PresentMon/ETW)   │          │ discovery/  mDNS Híbrido (QU Unicast + JmDNS)  │
│      │                                              │  Wi-Fi   │ transport/  OkHttp 3.12 WS + Validador LAN     │
│      ▼                                              │   LAN    │ session/    SessionManager + MultiPcSessionPool│
│ MobileServer ─── ws://<host>:<port>/nyfm (nyfm.v1) ◄├─────────►│ protocol/   ProtocolCodec (org.json v1)        │
│                  mDNS _nyfusion._tcp.local.         │          │ history/    MetricsHistoryBuffer (primitivas)  │
│                  Pareamento QR / PIN + Token SHA256 │          │ storage/    AndroidCredentialStore (API 17-36) │
└─────────────────────────────────────────────────────┘          │ ui/         XML Views + ViewBinding + Canvas   │
                                                                 └────────────────────────────────────────────────┘
```

### Estrutura de Diretórios e Pacotes

```text
FusionMonitorApp/
├── README.md
├── docs/
│   ├── tecnologias-e-decisoes.md      # Stack completa e justificativa de cada decisão técnica
│   ├── protocolo-mobile-v1.md         # Especificação oficial do protocolo LAN v1
│   ├── especificacao-ui-visual.md     # Tokens visuais, regras de sensores e telas
│   ├── nyfusion-mobile.html           # Protótipo visual de referência
│   └── plano-desenvolvimento.md       # Histórico de fases do projeto
├── gradle/
│   ├── libs.versions.toml             # Catálogo de versões Gradle
│   └── wrapper/                       # Gradle Wrapper 9.5.0
└── app/src/
    ├── main/
    │   ├── AndroidManifest.xml
    │   ├── assets/fonts/              # Fontes Oxanium e Manrope (TTF)
    │   ├── keepRules/rules.keep       # Regras R8/ProGuard para Release
    │   ├── res/                       # Layouts retrato/paisagem, drawables, temas e XMLs de segurança
    │   └── java/br/com/nyfari/fusionmonitorapp/
    │       ├── MainActivity.kt        # Tela inicial "Meus PCs", lista mDNS e fluxo de pareamento
    │       ├── discovery/             # MdnsDiscoveryClient, MdnsUnicastProbe (QU), MdnsRecordParser
    │       ├── history/               # MetricsHistoryBuffer (buffers circulares sem alocação)
    │       ├── protocol/              # Modelos v1, ProtocolCodec, QrPayloadParser, PinSanitizer
    │       ├── session/               # SessionManager, MultiPcSessionPool, SessionRegistry, SessionScheduler
    │       ├── storage/               # AndroidCredentialStore (Keystore adaptativo), AppPreferences
    │       ├── transport/             # OkHttpWebSocketTransport, LanAddressValidator, WebSocketTransport
    │       └── ui/
    │           ├── common/            # AppFonts, WindowInsetsHelper (imersivo API 17-36)
    │           ├── dashboard/         # DashboardActivity, DashboardFormatter, SparklineView, ThreadBarsView, RoundedProgressBarView
    │           ├── multipc/           # MultiPcDashboardActivity, MultiPcLogic
    │           └── pairing/           # QrScannerActivity (offline), QrViewfinderView
    ├── test/                          # 11 suítes de testes unitários JUnit 4 (JVM pura)
    └── androidTest/                   # Testes instrumentados (AndroidJUnitRunner + Espresso)
```

---

## Resumo das Tecnologias Utilizadas

| Camada | Tecnologia / Versão | Papel no Projeto |
|---|---|---|
| **Linguagem & Build** | Kotlin (built-in AGP `9.3.3`), Gradle `9.5.0`, JVM target `1.8` | Código principal e build com Configuration Cache |
| **Compatibilidade Android** | `minSdk 17`, `targetSdk 36`, `MultiDex 2.0.1` | Suporte do Android 4.2 (Dalvik) ao Android 16 |
| **Interface (UI)** | XML Views, `ViewBinding`, `AppCompat 1.6.1`, `Material 1.10.0`, `ConstraintLayout 2.1.4`, `RecyclerView 1.3.2`, Custom `Canvas` Views | Renderização leve a até 2 Hz (500 ms) sem alocações por frame |
| **Tipografia** | `Oxanium` + `Manrope` em `assets/fonts/` via `Typeface.createFromAsset` | Legibilidade técnica com algarismos tabulares (`tnum` na API 21+) |
| **WebSocket** | `OkHttp 3.12.13` (LTS) | Cliente RFC 6455 com subprotocolo `nyfm.v1`, DNS filtrado para LAN e `Proxy.NO_PROXY` |
| **Descoberta LAN** | `MdnsUnicastProbe` (QU `0x8001` custom) + `JmDNS 3.5.7` | Descoberta `_nyfusion._tcp.local.` com leitura de TXT records desde a API 17 |
| **Serialização JSON** | `org.json` nativo no APK + `org.json:json:20240303` em testes | Parse tolerante sem overhead de reflexão nem consumo extra de métodos DEX |
| **Leitor QR Code** | `ZXing core 3.3.3` + `android.hardware.Camera` | Leitura 100% offline sem CameraX, ML Kit ou Google Play Services |
| **Armazenamento Seguro** | `AndroidKeyStore` adaptativo (AES-GCM API 23+, RSA+AES API 18–22, `MODE_PRIVATE` API 17) | Proteção em repouso dos tokens de pareamento por `serverId` |
| **Testes** | `JUnit 4.13.2`, `AndroidX JUnit 1.3.0`, `Espresso 3.7.0` | Suíte TDD rápida na JVM com transportes, relógio e scheduler injetáveis |

> Para a documentação completa das tecnologias, alternativas descartadas, restrições da API 17 e trade-offs arquiteturais, consulte **[docs/tecnologias-e-decisoes.md](docs/tecnologias-e-decisoes.md)**.

---

## Requisitos e Como Compilar

### Pré-requisitos
- **Android Studio** recente compatível com **AGP 9.3.3** e **Gradle 9.5.0**
- **Android SDK 36** (`compileSdk = 36`, `minorApiLevel = 1`)
- **JDK** compatível com Gradle 9.5 (configurado no ambiente ou via Android Studio)
- Dispositivo físico ou emulador com **Android 4.2 (API 17)** ou superior na mesma rede Wi-Fi/LAN que o PC com **NyFusion Monitor**

### Comandos Gradle

Na raiz do repositório:

```bash
# Compilar o APK de depuração (Debug)
./gradlew assembleDebug

# Executar todos os testes unitários locais (JVM)
./gradlew testDebugUnitTest

# Instalar a versão Debug em um dispositivo/emulador conectado via ADB
./gradlew installDebug

# Executar análise estática do Android Lint
./gradlew lintDebug
```

> **Nota sobre build Release:** as regras R8/ProGuard já estão preparadas em [`app/src/main/keepRules/rules.keep`](app/src/main/keepRules/rules.keep), mas durante a fase `0.12.0-Alpha` a otimização de release (`optimization.enable`) permanece configurada como `false` em [`app/build.gradle.kts`](app/build.gradle.kts) até a etapa final de assinatura e validação em dispositivos de produção.

---

## Como Parear e Usar

1. No computador (Windows x64 ou macOS Intel), abra o **NyFusion Monitor** e clique em **MOBILE → Conectar celular…** (a janela de pareamento permanece aberta por 5 minutos).
2. Conecte o celular ou tablet à **mesma rede Wi-Fi/LAN** do computador.
3. Abra o **NyFusion Mobile** e escolha um dos métodos:
   - **Escanear QR Code:** aponte a câmera para o QR exibido no PC.
   - **Descoberta automática (mDNS):** selecione o PC listado em *Encontrados na rede local* e digite o **PIN de 6 dígitos**.
   - **IP / PIN manual:** informe o endereço IP e a porta mostrados na tela do desktop (padrão `47800`) e o PIN.
4. Após o pareamento inicial, o token do dispositivo é salvo localmente por `serverId` e as reconexões seguintes acontecem automaticamente.

---

## Segurança e Privacidade

- **Transporte LAN:** o protocolo usa WebSocket sem TLS (ws://). O pareamento não cifra o tráfego. Use somente redes locais confiáveis; não encaminhe a porta para a internet.
- **Estritamente local (LAN):** o app não usa nuvem, relay ou telemetria externa. `LanAddressValidator` bloqueia qualquer host/IP fora das faixas privadas e link-local (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `169.254.0.0/16`, `127.0.0.0/8`, `::1`, `fe80::/10`, `fc00::/7`, `localhost`, `*.local`), tanto na validação da entrada quanto no resolver DNS customizado do OkHttp, com `Proxy.NO_PROXY`.
- **Proteção de credenciais em repouso:** tokens são criptografados via `AndroidKeyStore` (AES-256-GCM na API 23+, AES-256-CBC embrulhado por RSA-2048 nas APIs 18–22, e sandbox `MODE_PRIVATE` na API 17).
- **Sem backup de tokens:** `android:allowBackup="false"`, [`backup_rules.xml`](app/src/main/res/xml/backup_rules.xml) e [`data_extraction_rules.xml`](app/src/main/res/xml/data_extraction_rules.xml) impedem exportação de credenciais para nuvem ou transferência entre aparelhos.
- **Logs sanitizados:** diagnósticos de rede e sessão não registram tokens, PINs ou códigos de pareamento.
- **Permissões mínimas:** rede/Wi-Fi/multicast para LAN e mDNS, e `CAMERA` declarada com `android:required="false"` (usada apenas na leitura de QR Code).

---

## Testes Automatizados

A camada de domínio, protocolo, descoberta, transporte, sessão e lógica de apresentação é coberta por testes unitários JUnit 4 em [`app/src/test/java/br/com/nyfari/fusionmonitorapp/`](app/src/test/java/br/com/nyfari/fusionmonitorapp/):

- `protocol/ProtocolCodecTest.kt` — serialização, parse tolerante, distinção `null` vs `0` e payload real da especificação v1.
- `protocol/QrAndPinTest.kt` — validação de QR (`v`, `app`, `exp`, `hosts`) e sanitização de PIN de 6 dígitos.
- `history/MetricsHistoryBufferTest.kt` — buffer circular, deduplicação, reset por queda de `seq` e cálculo de `1% low FPS`.
- `discovery/MdnsRecordParserTest.kt` e `discovery/MdnsUnicastProbeTest.kt` — filtragem `app=nyfm`, priorização de `hosts`, montagem de pacote QU e parse DNS/mDNS (PTR/SRV/TXT/A/AAAA).
- `transport/LanAddressValidatorTest.kt` e `transport/OkHttpWebSocketTransportTest.kt` — bloqueio de IPs públicos, IPv4/IPv6 e comportamento do transporte WebSocket.
- `session/SessionManagerTest.kt` e `session/MultiPcSessionPoolTest.kt` — ciclo completo de sessão, watchdog, backoff, revogação, isolamento entre PCs e ciclo de vida por *leases*.
- `ui/dashboard/DashboardFormatterTest.kt` e `ui/multipc/MultiPcLogicTest.kt` — formatação de sensores, limites térmicos, seleção de slots Multi-PC, desambiguação de nomes e elegibilidade do Modo Relógio.

---

## Documentação Complementar

- **[docs/tecnologias-e-decisoes.md](docs/tecnologias-e-decisoes.md)** — Detalhamento das tecnologias, versões fixadas, alternativas avaliadas e motivação técnica de cada decisão arquitetural.
- **[docs/protocolo-mobile-v1.md](docs/protocolo-mobile-v1.md)** — Contrato completo do Protocolo Mobile LAN v1 (mensagens, códigos de erro/fechamento, schema `MetricsSnapshot` e cenários de reconexão).
- **[docs/especificacao-ui-visual.md](docs/especificacao-ui-visual.md)** — Direção visual *Dark Hardware Telemetry*, paleta de tokens, restrições da API 17 e inventário de telas.
- **[docs/nyfusion-mobile.html](docs/nyfusion-mobile.html)** — Protótipo HTML/CSS de referência visual para Retrato, Paisagem e Multi-PC.
- **[docs/plano-desenvolvimento.md](docs/plano-desenvolvimento.md)** — Planejamento original por fases e histórico de entregas.

---

## Licença

Copyright © 2026 Nyfari

Este projeto é licenciado sob a **GNU General Public License v3.0 (GPL-3.0)**, nos mesmos termos do `fusion-monitor-cpp`.

Você pode usar, estudar, modificar e redistribuir este software, desde que:
- O código-fonte permaneça aberto;
- As obras derivadas também sejam licenciadas sob **GPL-3.0**;
- Os devidos créditos sejam mantidos ao projeto original e à **Nyfari**.

Consulte o arquivo **[LICENSE](LICENSE)** para o texto completo da licença.
