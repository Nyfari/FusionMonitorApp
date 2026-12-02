# Tecnologias Utilizadas e Decisões Arquiteturais — NyFusion Mobile

> **Projeto:** `FusionMonitorApp` (`br.com.nyfari.fusionmonitorapp`)  
> **Versão documentada:** `0.12.0-Alpha` (`versionCode = 12`)  
> **Escopo:** Registro técnico das bibliotecas, APIs, restrições de plataforma e do **porquê de cada decisão de engenharia** adotada no código-fonte atual.

---

## 1. Premissa Central do Projeto

Grande parte das escolhas técnicas deste repositório decorre de uma restrição de produto deliberada:

> **O aplicativo deve operar com fluidez tanto em aparelhos Android modernos (Android 16 / API 36) quanto em celulares e tablets legados (Android 4.2.2 Jelly Bean / API 17), reaproveitando hardware antigo como painel dedicado de telemetria de mesa 24/7.**

Manter `minSdk = 17` com `targetSdk = 36` impõe cuidados específicos em três frentes:
1. **Runtime Dalvik (API < 21):** limite de 64k referências por arquivo DEX, ausência de `java.nio.charset.StandardCharsets` (API 19+), coletor de lixo sensível a alocações frequentes e verificador de bytecode rígido quanto a referências diretas a classes de APIs mais novas.
2. **APIs de sistema ausentes na API 17:** `NsdManager.getAttributes()` (API 21+), `Camera2`/`CameraX` (API 21+), `res/font` (API 26+), `AndroidKeyStore` simétrico AES-GCM (API 23+), `SYSTEM_UI_FLAG_IMMERSIVE_STICKY` (API 19+) e `RenderEffect`/blur nativo (API 31+).
3. **Requisitos modernos do `targetSdk = 36`:** política de tráfego cleartext (`network_security_config.xml`), Edge-to-Edge / `WindowInsetsControllerCompat`, recortes de tela (`displayCutout`) e `data_extraction_rules.xml`.

---

## 2. Plataforma, Linguagem e Sistema de Build

### 2.1 `minSdk = 17`, `targetSdk = 36`, `compileSdk = 36.1`
- **Decisão:** Manter compatibilidade binária desde a API 17 (Android 4.2) enquanto compila e mira a API 36 (Android 16).
- **Por quê:** Viabiliza o uso de tablets antigos (ex.: dispositivos de 7" com Android 4.2.2) como monitores fixos de mesa ao lado do monitor do PC, sem abrir mão das garantias de ciclo de vida, segurança e exibição em tela cheia dos aparelhos recentes.
- **Trade-off:** Exige fixar versões compatíveis de bibliotecas AndroidX e isolar chamadas de APIs recentes em classes auxiliares anotadas com `@RequiresApi(...)` (padrão presente em `AndroidCredentialStore`, `AppFonts` e `WindowInsetsHelper`) para impedir `VerifyError` / `NoClassDefFoundError` na Dalvik.

### 2.2 Kotlin com AGP `9.3.3` (Built-in Kotlin), Gradle `9.5.0` e JVM `1.8`
- **Decisão:** Utilizar **Kotlin** com suporte nativo embutido no Android Gradle Plugin `9.3.3`, **Gradle Wrapper `9.5.0`**, **Configuration Cache** habilitado (`org.gradle.configuration-cache=true`) e compatibilidade de bytecode `JavaVersion.VERSION_1_8`.
- **Por quê:**
  - Null-safety do Kotlin reduz drasticamente erros com sensores opcionais (`Double?`) do protocolo v1, onde `null` ("desconhecido") tem semântica distinta de `0`.
  - O suporte built-in ao Kotlin no AGP 9 simplifica a configuração de plugins em `build.gradle.kts` e reduz atrito de versões.
  - O Configuration Cache acelera ciclos iterativos de compilação e execução da suíte TDD.
  - `JavaVersion.VERSION_1_8` mantém compatibilidade segura com desugaring para API 17 sem exigir desugaring de bibliotecas completas do JDK 11+.

### 2.3 `MultiDex` (`androidx.multidex:multidex:2.0.1`)
- **Decisão:** Habilitar `multiDexEnabled = true` em `app/build.gradle.kts` e declarar `androidx.multidex.MultiDexApplication` no `AndroidManifest.xml`.
- **Por quê:** No Android 4.2–4.4 (Dalvik, API < 21), o sistema carrega apenas um único arquivo `classes.dex` com limite de 65.536 referências de método. Somando Kotlin stdlib, AndroidX, Material, OkHttp, JmDNS e ZXing, o app ultrapassa esse limite; o `MultiDexApplication` garante carregamento confiável dos DEX secundários na API 17.

### 2.4 Versões Fixadas de AndroidX e Material Components
- **Decisão:** Fixar explicitamente em `app/build.gradle.kts`:
  - `androidx.activity:activity-ktx:1.8.2`
  - `androidx.appcompat:appcompat:1.6.1`
  - `androidx.constraintlayout:constraintlayout:2.1.4`
  - `androidx.core:core-ktx:1.12.0`
  - `androidx.recyclerview:recyclerview:1.3.2`
  - `com.google.android.material:material:1.10.0`
- **Por quê:** Versões posteriores dessas bibliotecas (como `core-ktx 1.13+`, `activity 1.9+`, `appcompat 1.7+` e `material 1.11+`) elevaram o `minSdk` mínimo para API 19 ou API 21, o que quebraria o manifesto na API 17.
- **Trade-off:** As anotações `//noinspection NewerVersionAvailable` documentam intencionalmente que a atualização não deve ser aplicada cegamente sem revisão do `minSdk`.

---

## 3. Interface Gráfica, Renderização e Tipografia

### 3.1 XML Views + `ViewBinding` + Custom `Canvas` Views (em vez de Jetpack Compose)
- **Decisão:** Construir todas as telas com layouts XML clássicos (`layout/`, `layout-land/`, `values-sw600dp/`), `ViewBinding` (`buildFeatures { viewBinding = true }`) e componentes customizados desenhados diretamente em `android.graphics.Canvas`.
- **Alternativas descartadas:** Jetpack Compose (exige `minSdk >= 21` e traz sobrecarga maior de runtime/memória em hardware de 2013); DataBinding (mais lento na compilação e desnecessário para o modelo de atualização direta de views).
- **Por quê:**
  - Compatibilidade nativa com API 17–36.
  - `ViewBinding` oferece acesso type-safe e null-safe às views sem reflexão em runtime.
  - Atualizações contínuas a até **2 Hz (500 ms)** — e até **3 PCs simultâneos** — atualizam apenas texto/atributos de views já infladas, sem recriar árvores de layout.
  - Em `MultiPcDashboardActivity`, atualizações vindas de múltiplas threads de sessão são **coalescidas em lote** no `mainHandler`, evitando redesenhos redundantes no mesmo frame.

### 3.2 Gráficos Leves em `Canvas` sem Alocação por Frame
- **Decisão:** Implementar views customizadas enxutas em vez de importar bibliotecas externas de gráficos (ex.: MPAndroidChart):
  - [`SparklineView`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/ui/dashboard/SparklineView.kt): gráfico de linha + preenchimento translúcido de área com `Path`, `Paint` e `FloatArray` pré-alocados, suportando lacunas (`Float.NaN`) quando um sensor fica ausente e escala automática opcional.
  - [`ThreadBarsView`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/ui/dashboard/ThreadBarsView.kt): equalizador de barras verticais para `cpu.perThread` reutilizando `RectF` e `FloatArray`.
  - [`RoundedProgressBarView`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/ui/dashboard/RoundedProgressBarView.kt): barra horizontal em pílula desenhada via `drawRoundRect`, assegurando cantos perfeitamente arredondados mesmo na API 17 (onde drawables `ProgressBar` frequentemente deformam o raio em escalas baixas).
  - [`QrViewfinderView`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/ui/pairing/QrViewfinderView.kt): máscara e mira de escaneamento do leitor QR.
- **Por quê:** Zero pressão de Garbage Collector na Dalvik durante operação contínua 24/7, controle visual pixel-perfect alinhado a `docs/nyfusion-mobile.html` e economia de dezenas de milhares de métodos no DEX.

### 3.3 Tipografia Embarcada (`Oxanium` + `Manrope`) em `assets/fonts/`
- **Decisão:** Embarcar os arquivos `.ttf` das fontes **Oxanium** (números e títulos técnicos) e **Manrope** (textos de interface) em `app/src/main/assets/fonts/`, carregados com cache em memória via `Typeface.createFromAsset` em [`AppFonts.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/ui/common/AppFonts.kt).
- **Por quê:**
  - `res/font/` nativo só foi introduzido no Android 8.0 (API 26), e o carregamento via `assets/fonts/` funciona identicamente da API 17 à API 36.
  - Algarismos tabulares (`fontFeatureSettings = "tnum"`) são aplicados na API 21+ por meio da classe auxiliar isolada `Api21FontFeatureHelper`, impedindo que os valores numéricos oscilem horizontalmente quando mudam a cada 500 ms.

### 3.4 Modo Tela Cheia Imersivo Progressivo e Proteção de Tela 24/7
- **Decisão:** Centralizar o modo imersivo em [`WindowInsetsHelper.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/ui/common/WindowInsetsHelper.kt) com comportamento escalonado por nível de API:
  - **API 30+ (Android 11–16):** `WindowInsetsControllerCompat` com `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`.
  - **API 19–29 (Android 4.4–10):** `SYSTEM_UI_FLAG_IMMERSIVE_STICKY` + flags de layout/ocultação.
  - **API 17–18 (Android 4.2–4.3):** `FLAG_FULLSCREEN` + `HIDE_NAVIGATION` + `LOW_PROFILE` combinados com um listener de reocultação automática após `2,5 s` (`LEGACY_REHIDE_DELAY_MS`).
  - **API 28+ (Android 9+):** `Api28CutoutHelper` com `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` e aplicação de padding apenas para `displayCutout` (evitando margens mortas das barras ocultas).
- **Decisão visual (Dark Flat + Modo Relógio + Anti Burn-in):**
  - Evitou-se blur/glassmorphism (`RenderEffect` só existe na API 31+ e é custoso em GPUs antigas), priorizando cartões escuros sólidos (`#0B0E14` / `#131822` / `#1B2230`) com borda `1 dp` e barra lateral de acento `3 dp`.
  - Para uso contínuo 24/7 em telas OLED/AMOLED ou LCD antigas, o app implementa **Modo Relógio (`#000000`)** após 2 min sem jogo ativo e **deslocamento anti burn-in (`±2 px/min`)**.

---

## 4. Protocolo, Serialização e Histórico de Métricas

### 4.1 `org.json` Nativo no APK + `org.json:json:20240303` em Testes
- **Decisão:** Implementar [`ProtocolCodec.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/protocol/ProtocolCodec.kt) e [`QrPayloadParser.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/protocol/QrPayloadParser.kt) diretamente sobre `org.json` (`JSONObject` / `JSONArray`), adicionando `org.json:json:20240303` exclusivamente como `testImplementation` para executar testes unitários na JVM sem Android SDK.
- **Alternativas descartadas:** Gson, Moshi, Jackson e `kotlinx.serialization`.
- **Por quê:**
  - **Zero impacto no APK/DEX:** `org.json` já faz parte do framework Android desde a API 1.
  - **Sem reflexão nem geração pesada de código:** elimina problemas com R8/ProGuard em classes de modelo e reduz tempo de inicialização em CPUs antigas.
  - **Controle exato dos contratos do protocolo v1 (§7.1, §10, §11):** ignora silenciosamente campos e tipos desconhecidos (compatibilidade futura aditiva), lê números reais como `Double` convertendo valores não finitos em `null`, e garante que `JSONObject.isNull(...)` nunca transforme `null` em `0` nem na string literal `"null"`.

### 4.2 `MetricsHistoryBuffer` com Arrays Primitivos Circulares
- **Decisão:** Armazenar o histórico das séries temporais (`DEFAULT_CAPACITY = 120` amostras) em arrays primitivos fixos (`LongArray` e `FloatArray`) dentro de [`MetricsHistoryBuffer.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/history/MetricsHistoryBuffer.kt), usando `Float.NaN` para representar ausência de sensor (`null`).
- **Por quê:**
  - Evita boxing (`Float`/`Double`) e alocação de listas/objetos a cada snapshot (até 2 vezes por segundo por PC).
  - O método `copySeriesInto(...)` copia os pontos diretamente para buffers pré-alocados na Activity (`sparkTimestamps`, `sparkValues`), zerando alocações no caminho crítico de renderização.
  - Encapsula invariantes do protocolo: deduplicação por `seq`, reset automático do buffer quando `seq` diminui (reinício do servidor desktop) e descarte de amostras com `hardwareValid == false`.

---

## 5. Rede, Transporte WebSocket e Descoberta na LAN

### 5.1 `OkHttp 3.12.13` (Branch LTS) para Transporte WebSocket
- **Decisão:** Utilizar `com.squareup.okhttp3:okhttp:3.12.13` em [`OkHttpWebSocketTransport.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/transport/OkHttpWebSocketTransport.kt).
- **Evolução em relação ao plano inicial:** O planejamento inicial (`docs/plano-desenvolvimento.md`) considerou `org.java-websocket:Java-WebSocket`, mas na implementação optou-se pelo **OkHttp 3.12.13** (mantido pela Square como branch LTS para Android legado).
- **Por quê:**
  - **Compatibilidade total com API 17:** OkHttp 4.x/5.x exigem Android 5.0+ (API 21+) e usam APIs/JVM mais novas; o `3.12.13` suporta Android 2.3+ (API 9+) sem depender de `java.nio.charset.StandardCharsets` (API 19+).
  - **Conformidade RFC 6455 madura:** suporta cabeçalho `Sec-WebSocket-Protocol: nyfm.v1`, controle automático de ping/pong (configurado a cada `15 s`), timeouts granulares (`connectTimeout`, `readTimeout` de handshake de `5 s`, `writeTimeout` de `10 s`) e preservação do código de fechamento protocolar (`4403`, `4409`, `1001`) mesmo se ocorrer TCP RST após `onClosing`.
  - **Customização de segurança na camada de rede:** permite injetar `Proxy.NO_PROXY` (evitando desvio de tráfego LAN por proxies do sistema) e um `Dns` customizado que filtra os IPs resolvidos antes da abertura do socket.
  - **Cancelamento rápido em sockets half-open:** ao encerrar por timeout de watchdog/autenticação, chama `close` + `cancel()` para não ficar bloqueado aguardando close frame de um peer inacessível.

### 5.2 Restrição Estrita à LAN (`LanAddressValidator` + `network_security_config.xml`)
- **Decisão:** Permitir tráfego `ws://` em [`network_security_config.xml`](../app/src/main/res/xml/network_security_config.xml) (`cleartextTrafficPermitted="true"`) e impor restrição estrita a endereços de rede local na aplicação via [`LanAddressValidator.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/transport/LanAddressValidator.kt).
- **Por quê:**
  - O protocolo desktop v1 opera sobre `ws://` em LAN (sem TLS/certificados autoassinados) e o Android 9+ bloqueia cleartext por padrão.
  - O `network_security_config.xml` do Android **não suporta faixas CIDR** (como `192.168.0.0/16` ou `10.0.0.0/8`) dentro de `<domain-config>`.
  - Por isso, a defesa real é aplicada em **duas barreiras** no código: validação sintática do host na entrada (aceitando apenas IPs privados/link-local/loopback, `localhost` e `*.local`) e validação dos `InetAddress` efetivamente resolvidos no `Dns` customizado do OkHttp (incluindo IPv4 mapeado em IPv6 `::ffff:a.b.c.d`). Assim, tokens nunca trafegam em claro para endereços públicos na internet.

### 5.3 Descoberta mDNS Híbrida (`MdnsUnicastProbe` QU + `JmDNS 3.5.7`)
- **Decisão:** Implementar descoberta híbrida em [`MdnsDiscoveryClient.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/discovery/MdnsDiscoveryClient.kt), combinando:
  1. [`MdnsUnicastProbe.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/discovery/MdnsUnicastProbe.kt): cliente DNS/mDNS leve escrito em Kotlin puro que envia consultas PTR com **bit QU (`0x8001`, resposta unicast — RFC 6762 §5.4/§5.5)** a partir de uma porta UDP efêmera (`TTL = 255`) para `224.0.0.251:5353`, repetida periodicamente a cada `5 s` enquanto a tela de descoberta está ativa.
  2. **`org.jmdns:jmdns:3.5.7` + `WifiManager.MulticastLock`:** rodando em paralelo para escutar anúncios espontâneos e eventos de remoção (`serviceRemoved`).
  3. **Priorização de interface Wi-Fi (`findLocalWifiIpv4Address`):** escolhe explicitamente o IPv4 da interface Wi-Fi ativa (ou `wlan*`/`eth*`/`en*`), ignorando interfaces móveis (`rmnet`, `ccmni`) e VPNs (`tun`, `ppp`).
  4. **Priorização de `TXT hosts` (`MdnsRecordParser`):** dá preferência aos IPs IPv4 filtrados enviados no registro `TXT hosts` pelo desktop antes do endereço resolvido de `<pc>.local`.
- **Alternativas descartadas:**
  - `android.net.nsd.NsdManager`: `NsdServiceInfo.getAttributes()` para leitura de TXT records (`app=nyfm`, `id`, `hosts`, `proto`, `schema`) **só existe a partir da API 21**, impossibilitando suporte à API 17–19.
  - `JmDNS` isolado: envia apenas consultas **QM (`0x0001`, resposta multicast)**; em redes Wi-Fi cujos roteadores filtram multicast ou quando o serviço `dnscache` do Windows (`DnsServiceRegister`) responde prioritariamente a consultas QU unicast, o `JmDNS` sozinho não recebia os anúncios.
  - Versões mais recentes do JmDNS que dependem de APIs Java mais novas: `3.5.7` é estável e compatível com API 17.
- **Por quê:** Garante descoberta rápida (sub-segundo via QU), contínua (varredura periódica + listener JmDNS) e imune a IPs inalcançáveis de adaptadores virtuais Windows (Hyper-V/WSL).

---

## 6. Sessão, Concorrência e Arquitetura Multi-PC

### 6.1 `SessionManager` com `ExecutorSessionScheduler` Single-Thread (sem Coroutines)
- **Decisão:** Implementar a máquina de estados de sessão ([`SessionManager.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/session/SessionManager.kt)) executando todas as transições, timers de watchdog, timeouts de autenticação/pong e agendamentos de backoff em um único `ScheduledExecutorService` por sessão ([`ExecutorSessionScheduler`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/session/SessionScheduler.kt)), abstraindo tempo (`SessionClock`) e agendamento (`SessionScheduler`) por interfaces.
- **Alternativas descartadas:** `kotlinx.coroutines` / `Flow`.
- **Por quê:**
  - **Simplicidade e ausência de condições de corrida:** todas as mutações de estado da sessão são serializadas em uma única thread dedicada (`nyfm-pc-<id>`), dispensando travas complexas.
  - **Menor footprint no APK/DEX:** evita adicionar `kotlinx-coroutines-core`/`android` no orçamento de métodos da API 17.
  - **Testabilidade determinística:** nos testes unitários JUnit, `SessionScheduler` e `SessionClock` são substituídos por implementações síncronas/fakes que avançam o tempo virtualmente sem `Thread.sleep`, testando cenários de 10 s, 30 s e watchdog em milissegundos.

### 6.2 `MultiPcSessionPool` + `SessionRegistry` com Controle por *Leases*
- **Decisão:** Manter o pool de sessões fora das Activities em [`SessionRegistry.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/session/SessionRegistry.kt) e [`MultiPcSessionPool.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/session/MultiPcSessionPool.kt), indexado por `serverId`, com ciclo de vida regido por `acquireLease(ownerId)` e `releaseLease(ownerId)`.
- **Por quê:**
  - **Isolamento de falhas:** cada PC tem seu próprio `SessionManager`, sua própria thread agendadora e seu próprio `MetricsHistoryBuffer`.
  - **Zero reconexão em rotação de tela e troca de telas:** ao girar o celular (retrato ↔ paisagem) ou alternar entre `DashboardActivity` (1 PC) e `MultiPcDashboardActivity` (até 3 PCs), as conexões WebSocket autenticadas permanecem vivas.
  - **Limpeza garantida de recursos:** quando o último consumidor libera seu *lease* (`activeLeases.isEmpty()`), `disconnectAll()` encerra todos os sockets e threads de forma limpa, evitando vazamentos em segundo plano.
  - **Regras puras de apresentação isoladas (`MultiPcLogic`):** seleção de slots (1–3), priorização de PCs online, desambiguação de nomes repetidos e regras de Modo Relógio ficam em objeto Kotlin puro sem dependência de Android, 100% coberto por testes JVM.

---

## 7. Leitura de QR Code Offline

### 7.1 `ZXing core 3.3.3` + `android.hardware.Camera` (Camera1)
- **Decisão:** Implementar [`QrScannerActivity.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/ui/pairing/QrScannerActivity.kt) usando `android.hardware.Camera` + `SurfaceView` + `com.google.zxing:core:3.3.3` (`MultiFormatReader` restrito a `BarcodeFormat.QR_CODE` e `UTF-8`), declarando `<uses-feature android:name="android.hardware.camera" android:required="false" />`.
- **Alternativas descartadas:** ML Kit Barcode Scanning (exige API 21+ e Google Play Services / binários nativos grandes), CameraX (exige API 21+), ZXing 3.4+ (introduz `java.nio.charset.StandardCharsets` da API 19, causando crash no Android 4.2).
- **Por quê:**
  - Funciona **100% offline** em qualquer dispositivo Android 4.2 a Android 16, inclusive dispositivos sem Google Play Services (ex.: tablets antigos ou ROMs AOSP).
  - Mantém o APK enxuto e oferece fallback imediato para pareamento por PIN/IP quando a permissão de câmera é negada ou o aparelho não possui câmera.

---

## 8. Segurança e Armazenamento de Credenciais

### 8.1 `AndroidCredentialStore` com Criptografia Adaptativa (API 17–36)
- **Decisão:** Persistir `{serverId, deviceId, token, knownHosts, ...}` em [`AndroidCredentialStore.kt`](../app/src/main/java/br/com/nyfari/fusionmonitorapp/storage/AndroidCredentialStore.kt) com três níveis de proteção em repouso, prefixando o payload (`gcm1:`, `cbc1:`, `p17:`) para permitir evolução segura:
  - **API 23+ (Android 6.0+):** chave simétrica **AES-256-GCM** gerada e armazenada no `AndroidKeyStore` (`Api23KeyStoreCrypto`), com IV aleatório por gravação e autenticação de integridade GCM (tag 128 bits).
  - **API 18–22 (Android 4.3–5.1):** chave aleatória **AES-256-CBC** (PKCS5Padding + `SecureRandom` IV) embrulhada por um par de chaves **RSA-2048** armazenado no `AndroidKeyStore` (`Api18KeyStoreCrypto`), já que o Keystore dessas versões ainda não suportava chaves AES diretamente.
  - **API 17 (Android 4.2):** fallback documentado em `SharedPreferences` `MODE_PRIVATE` protegido pelo isolamento de UID do sandbox Linux + bloqueio de backup (pois o `AndroidKeyStore` público foi introduzido apenas na API 18).
- **Alternativas descartadas:** `androidx.security:security-crypto` (`EncryptedSharedPreferences`) — exige `minSdk >= 21` (e foi descontinuado pelo Jetpack).
- **Por quê:** Entrega criptografia moderna com hardware-backed Keystore na imensa maioria dos dispositivos, sem quebrar compatibilidade nem verificação Dalvik na API 17 (graças ao isolamento em objetos `@RequiresApi`).

### 8.2 Bloqueio de Backup e Regras de Empacotamento
- **Decisão:** Configurar `android:allowBackup="false"`, [`backup_rules.xml`](../app/src/main/res/xml/backup_rules.xml) (API ≤ 30) e [`data_extraction_rules.xml`](../app/src/main/res/xml/data_extraction_rules.xml) (API 31+) excluindo `sharedpref`, `database` e `file`.
- **Por quê:** Impede que tokens de pareamento sejam copiados para Google Drive / cloud backup ou transferidos silenciosamente para outro aparelho (onde o `AndroidKeyStore` nem sequer conseguiria descriptografar a chave).
- **Regras R8/ProGuard ([`keepRules/rules.keep`](../app/src/main/keepRules/rules.keep)):** Já preservam `javax.jmdns.**`, `com.google.zxing.**` e suprimem warnings de dependências opcionais de OkHttp/Okio/SLF4J para quando a otimização de Release (`optimization.enable = true`) for ativada na preparação de produção.

---

## 9. Estratégia de Testes e Qualidade

- **Decisão:** Concentrar a lógica de negócio crítica em classes puras Kotlin/JVM (sem dependência direta de `android.*`) e testá-la com **JUnit 4 (`4.13.2`)** + **`org.json:json:20240303`**, reservando **AndroidX JUnit (`1.3.0`)** e **Espresso (`3.7.0`)** para testes instrumentados.
- **Por quê:**
  - Permite ciclo **TDD (Red → Green → Refactor)** sub-segundo na JVM para protocolo, codec JSON, parser mDNS/QU, validador LAN, máquina de estados de sessão, pool Multi-PC, buffer circular e formatação de métricas.
  - Dispensa frameworks pesados como Robolectric para validar 100% da lógica crítica de rede, reconexão e formatação.

---

## 10. Tabela Consolidada de Dependências

| Dependência | Versão | Escopo | Motivo da Escolha / Fixação |
|---|---|---|---|
| `com.android.application` (AGP) | `9.3.3` | Plugin | Build moderno com Kotlin built-in e `compileSdk 36.1` |
| `androidx.activity:activity-ktx` | `1.8.2` | `implementation` | Edge-to-edge (`enableEdgeToEdge`) e Activity Result API compatíveis com API 17 |
| `androidx.appcompat:appcompat` | `1.6.1` | `implementation` | Compatibilidade de tema escuro, dialogs e Activities desde API 17 |
| `androidx.constraintlayout:constraintlayout` | `2.1.4` | `implementation` | Hierarquias planas de layout retrato/paisagem compatíveis com API 17 |
| `androidx.core:core-ktx` | `1.12.0` | `implementation` | `WindowCompat` / `WindowInsetsControllerCompat` / `ViewCompat` até API 17 |
| `androidx.recyclerview:recyclerview` | `1.3.2` | `implementation` | Listas eficientes compatíveis com API 17 |
| `com.google.android.material:material` | `1.10.0` | `implementation` | Componentes Material com tema escuro compatível com API 17 |
| `com.squareup.okhttp3:okhttp` | `3.12.13` | `implementation` | Branch LTS WebSocket RFC 6455 compatível com API 9+ (sem `StandardCharsets`) |
| `org.jmdns:jmdns` | `3.5.7` | `implementation` | Listener mDNS/DNS-SD com suporte a TXT records desde API 17 |
| `com.google.zxing:core` | `3.3.3` | `implementation` | Decodificação QR 100% offline livre de APIs >= 19 (`StandardCharsets`) |
| `androidx.multidex:multidex` | `2.0.1` | `implementation` | Suporte a múltiplos DEX na Dalvik (API 17–20) |
| `junit:junit` | `4.13.2` | `testImplementation` | Suíte de testes unitários JVM rápida |
| `org.json:json` | `20240303` | `testImplementation` | Implementação JVM de `org.json` espelhando a biblioteca nativa do Android |
| `androidx.test.ext:junit` | `1.3.0` | `androidTestImplementation` | Runner JUnit para testes instrumentados |
| `androidx.test.espresso:espresso-core` | `3.7.0` | `androidTestImplementation` | Testes instrumentados de interface Android |
