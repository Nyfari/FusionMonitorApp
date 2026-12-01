# Especificação de UI e Guia para Criação de Mockups — NyFusion Mobile

> **Objetivo deste documento:** servir como guia completo para você desenhar ou gerar imagens de referência da interface do **NyFusion Mobile** (Figma, ferramentas de imagem/IA, rascunhos) garantindo **100% de alinhamento** com:
> 1. Os dados reais entregues pelo [protocolo-mobile-v1.md](./protocolo-mobile-v1.md);
> 2. As capacidades e limites do **Android 4.2+ (`minSdk = 17`, XML Views + Canvas)**, para que tudo o que for desenhado nas imagens possa ser implementado fielmente e rode fluido a até 2 Hz (500 ms).

---

## 1. Conceito do Produto e Direção Visual

- **Nome do App:** **NyFusion Mobile**
- **Propósito:** Monitor de telemetria de PC em tempo real via rede local (LAN), usado em dois cenários principais:
  1. **Celular na mão (Retrato):** conferência rápida de FPS, temperaturas e uso durante jogos/testes.
  2. **Painel de Mesa (Paisagem / Tablet antigo):** celular ou tablet dedicado apoiado abaixo ou ao lado do monitor do PC, exibindo métricas continuamente com leitura fácil a **60–80 cm de distância**.
- **Personalidade visual:** *Dark Hardware Telemetry* — escuro profundo, limpo, técnico, moderno, de altíssimo contraste, sem ruído visual desnecessário (inspirado em painéis de instrumentação/hardware, não em apps genéricos de formulário).

### 1.1 Restrições Técnicas que Impactam o Visual (Android 4.2+)

Para que as imagens criadas sejam **100% implementáveis** em Android 4.2 a Android 16 sem travamentos:

| Pode usar à vontade (nativo e fluido) | Evitar nos mockups (incompatível ou pesado na API 17) |
|---|---|
| Fundos escuros sólidos e cartões com borda fina (`1dp`) | **Glassmorphism / Blur de fundo em tempo real** (`backdrop-filter` / `RenderEffect` só existe na API 31+) |
| Cantos arredondados limpos (`12dp`–`16dp`) | Sombras difusas pesadas e múltiplas camadas translúcidas sobrepostas |
| Tipografia forte com **números grandes e alinhados** (monospace / tabular) | Textos decorativos minúsculos (< `11sp`) ou fontes de baixo contraste |
| Gráficos de linha/área limpos (Canvas), barras de progresso e arcos/gauges 2D | Gráficos 3D, animações de partículas, mesh gradients complexos |
| Badges/pills coloridas de status (`Online`, `Direct3D 11`, `Zero-RPM`, `1.0 s`) | Efeitos neon com brilho (glow) difuso excessivo sobre fundo animado |

### 1.2 Sugestão de Paleta Base (Você pode ajustar nas suas imagens!)

| Papel | Hex sugerido | Uso |
|---|---|---|
| Fundo da tela (`bg_canvas`) | `#0B0E14` | Fundo principal (confortável no escuro / OLED friendly) |
| Cartão (`bg_surface`) | `#131822` | Superfície dos cartões de métricas |
| Superfície elevada (`bg_elevated`) | `#1B2230` | Chips, pills, barra superior, sub-blocos |
| Borda sutil (`border_subtle`) | `#263042` | Contorno fino (`1dp`) dos cartões |
| Texto primário (`text_primary`) | `#F3F6FC` | Números principais e títulos |
| Texto secundário (`text_secondary`) | `#8E9BB0` | Rótulos (`USO`, `TEMP`, `CLOCK`, `VRAM`) |
| Acento **CPU** | `#38BDF8` (Ciano/Azul) | Barras, ícone e linha do gráfico da CPU |
| Acento **GPU** | `#34D399` (Verde Esmeralda) | Barras, ícone e linha do gráfico da GPU |
| Acento **RAM** | `#A78BFA` (Violeta) | Barras e linha do gráfico de Memória |
| Acento **FPS / Frame** | `#F59E0B` (Âmbar/Laranja) | Destaque de FPS, 1% Low e Frametime |
| Alerta térmico / Erro | `#F97316` (Atenção) / `#EF4444` (Crítico) | Temp alta, desconexão, erro de pareamento |

---

## 2. Dados Reais Disponíveis no Protocolo v1 (O que PODE e o que NÃO PODE aparecer)

> **Regra de ouro:** não coloque nas imagens métricas que o servidor desktop **não envia** na v1 (ex.: velocidade de rede, uso/temperatura de SSD/HD, controle de velocidade das ventoinhas ou desligar o PC).

### O que o servidor ENVIA em cada `snapshot`:
- **Conexão / Sessão:** Nome do PC (`DRAGON`), status da conexão, latência RTT (`ping`/`pong`, ex.: `4 ms`), intervalo efetivo (`0,5 s`, `0,75 s`, `1,0 s`, `1,5 s`, `2,0 s`), versão do app desktop (`0.2.0`).
- **Frame / Jogo (`frame`):**
  - Ativo ou inativo (`active`)
  - Nome do executável (`EACefSubProcess.exe` / `Cyberpunk2077.exe`)
  - API gráfica (`Direct3D 11`, `Direct3D 12`, `Vulkan`, `OpenGL`)
  - Present Mode (`Composed: Flip`, `Hardware: Independent Flip`)
  - **FPS médio** (`75.0`), **1% Low FPS** (calculado: `1000 / frameTimeP99Ms`, ex.: `69.2`), **Frametime médio** (`13.3 ms`)
  - Quando sem jogo: mensagem de status em português enviada pelo PC (ex.: `"captura de FPS parada (sem jogo detectado)"`).
- **CPU (`cpu`):**
  - Modelo (`Intel Xeon E5-2690 v3` / `Ryzen 7 5800X`)
  - **Uso total (%)**, **Frequência média (MHz / GHz)**, **Cores / Threads** (`12C / 24T`)
  - **Condicionais (podem ser `null` no Windows sem driver PawnIO — ocultar quando ausentes!):**
    - Temperatura principal (`tempC`), Temperatura do pacote (`pkgTempC`)
    - Potência do pacote (`powerW`), Potência DRAM (`dramPowerW`)
    - Temperaturas por núcleo (`coreTempsC[]`)
    - Ventoinhas da placa-mãe (`fans[]`: nome + RPM)
  - **Por Thread (`perThread[]`):** lista com `id`, `usage (%)` e `freqMHz` para cada thread lógica (ex.: 16 ou 24 threads).
- **GPU (`gpu`):**
  - Vendor (`AMD`, `NVIDIA`, `Intel`), Modelo (`AMD Radeon RX 6750 XT`), Driver (`32.0.21045.29003`)
  - **Uso (%)**, **Temp Edge (°C)**, **Temp Hotspot (°C)**, **Clock (MHz)**, **Potência (W)**, **Tensão (mV)**
  - **Ventoinha (RPM):** `0` significa **Zero-RPM (parada)** e deve aparecer; `null` significa indisponível e deve ser oculto.
  - **VRAM:** usada / total (`1.7 / 12.0 GiB` ou `1695 / 12272 MiB`).
- **Memória RAM (`memory`):**
  - **Uso (%)**, **Usada**, **Livre** e **Total** (ex.: `12.8 / 31.8 GiB · 40.2%`).

---

## 3. Inventário de Telas para Criar Imagens

### Tela 1 — Meus PCs (Início & Descoberta LAN)
**Proporção sugerida:** Retrato `9:19.5` (ex.: `1080×2340`).

**Elementos obrigatórios:**
1. **Top bar:** Logo/título **NyFusion Mobile** + botão discreto de atualização da busca LAN.
2. **Seção "PCs Salvos" (já pareados):**
   - Cartões clicáveis com nome do PC (`DRAGON`), último IP/porta (`192.168.0.30:47800`), badge de status (`Disponível na rede` em verde ou `Offline` em cinza), botão rápido **Conectar** e menu (`⋮`) para Esquecer PC.
3. **Seção "Descobertos na Rede Local (mDNS)":**
   - Indicador sutil de varredura (`Procurando PCs no Wi-Fi...`).
   - Lista de PCs encontrados ainda não pareados (`WORKSTATION-PC · 192.168.0.45`) com ação **Parear com PIN**.
4. **Ação Principal (FAB ou barra inferior fixa):**
   - Botão em destaque **"Adicionar PC"** (ícone de QR Code) + ação secundária **"Inserir IP manual"**.
5. *(Variante 1B opcional — Primeiro Uso / Vazio):* Ilustração minimalista de PC ↔ Celular na LAN, passo a passo curto ("No PC, abra o NyFusion Monitor → MOBILE") e botão principal **"Escanear QR Code"**.

```text
+--------------------------------------+
| NyFusion Mobile                  [↻] |
+--------------------------------------+
| MEUS PCS                             |
| +----------------------------------+ |
| | [●] DRAGON                   [⋮] | |
| |     192.168.0.30:47800 · Online  | |
| |     [       Conectar        ]    | |
| +----------------------------------+ |
|                                      |
| ENCONTRADOS NA REDE LOCAL            |
| +----------------------------------+ |
| | [PC] NOTEBOOK-DEV       [Parear] | |
| |      192.168.0.42:47800          | |
| +----------------------------------+ |
|                                      |
|  [  Escanear QR Code  ]  [ IP/PIN ]  |
+--------------------------------------+
```

---

### Tela 2 — Pareamento (Adicionar PC)
Duas telas/abas bem limpas:

#### Tela 2A — Leitor de QR Code
**Proporção:** Retrato `9:19.5`.
- Fundo de pré-visualização da câmera com máscara escura translúcida e **moldura quadrada central** (cantos destacados na cor de acento).
- Topo: botão Voltar + título **"Escanear QR Code"**.
- Abaixo da moldura: instrução curta — *"No NyFusion Monitor do PC, abra **MOBILE → Conectar celular** e aponte a câmera."*
- Rodapé: botão secundário **"Prefere digitar o PIN?"** (leva para a Tela 2B).

#### Tela 2B — Conexão via PIN / IP Manual
**Proporção:** Retrato `9:19.5`.
- Cabeçalho: Voltar + **"Parear com PIN"**.
- Bloco **Servidor:** mostra o PC selecionado (`DRAGON · 192.168.0.30:47800`) **ou** dois inputs lado a lado (`Endereço IP / Host` e `Porta` padrão `47800`).
- Bloco **PIN de 6 dígitos:** 6 caixas estilizadas (ou input grande monospace agrupado `248 913`) com teclado numérico.
- Bloco **Nome deste dispositivo:** campo pré-preenchido (ex.: `Galaxy Tab Mesa`, máx. 64 caracteres).
- Mensagem de feedback (estado de erro opcional): faixa discreta âmbar/vermelha (*"Pareamento fechado no PC. Abra 'Conectar celular' e tente novamente."*).
- Botão primário grande: **"Parear e Conectar"**.

---

### Tela 3 — Dashboard Principal (Modo Retrato — Celular)
**Proporção:** Retrato `9:19.5` (tela com rolagem vertical fluida).

**Estrutura de cima para baixo:**
1. **Header compacto fixo:**
   - Esquerda: ponto verde de status + **`DRAGON`** + subtexto `Online · 4 ms`.
   - Direita: chip clicável do intervalo efetivo (**`1,0 s ▾`**), ícone Tela Cheia / Paisagem, ícone Configurações (`⚙`).
2. **Cartão 1 — Frame / Jogo (Destaque em Âmbar):**
   - Topo: nome do jogo (`Cyberpunk2077.exe` ou `EACefSubProcess.exe`) + pills `Direct3D 12` e `Hardware: Independent Flip`.
   - Corpo principal: número gigante **`75`** (`FPS`), ao lado dois sub-valores alinhados: **`69`** (`1% LOW`) e **`13,3 ms`** (`FRAMETIME`).
   - Base: sparkline/gráfico de linha fino de FPS em tempo real.
3. **Cartão 2 — CPU (Acento Ciano):**
   - Topo: `CPU` + modelo resumido (`Xeon E5-2690 v3 · 12C/24T`).
   - Linha principal: **`28%`** (grande) + barra de uso + métricas lado a lado: Clock **`2,64 GHz`**, Temp **`54°C`** *(ocultar se `null`)*, Energia **`62 W`** *(ocultar se `null`)*.
   - Gráfico histórico de uso da CPU.
   - Rodapé expansível: **`Ver 24 threads ▾`** (quando aberto, mostra grade compacta de mini-barras verticais/horizontais 0..23).
4. **Cartão 3 — GPU (Acento Verde Esmeralda):**
   - Topo: `GPU` + modelo (`AMD Radeon RX 6750 XT`) + badge `AMD`.
   - Linha principal: **`64%`** (grande) + barra de uso + Temp **`58°C`** (Hotspot **`66°C`**).
   - Grade 2×2 compacta: Clock **`2410 MHz`**, Energia **`145 W`**, Fan **`0 RPM (Zero-RPM)`** ou **`1450 RPM`**, Tensão **`1085 mV`**.
   - Barra dedicada de **VRAM:** `4,8 / 12,0 GiB (40%)`.
   - Gráfico histórico de uso/temperatura da GPU.
5. **Cartão 4 — Memória RAM (Acento Violeta):**
   - Topo: `MEMÓRIA RAM` + **`40,2%`**.
   - Valores: **`12,8 GiB`** usada · **`19,0 GiB`** livre · **`31,8 GiB`** total.
   - Barra de progresso + mini-gráfico histórico.

```text
+--------------------------------------+
| ● DRAGON  4ms      [1,0s ▾] [⛶] [⚙] |
+--------------------------------------+
| FRAME · Cyberpunk2077.exe    [DX12]  |
|  75 FPS    |  69 1% LOW  | 13,3 ms   |
|  ~~~^~~^~~~^~~~^~~~~~~~ (sparkline)  |
+--------------------------------------+
| CPU · Xeon E5-2690 v3       12C/24T  |
|  28%  [████░░░░░░░░]  2,64 GHz       |
|  ~~~^~~~^~~~~~~ (gráfico histórico)  |
|  Ver 24 threads                  [▾] |
+--------------------------------------+
| GPU · Radeon RX 6750 XT       [AMD]  |
|  64%  [████████░░░░]  58°C (HS 66°)  |
|  2410 MHz | 145 W | 0 RPM | 1085 mV  |
|  VRAM [█████░░░░░░░]  4,8 / 12,0 GiB |
|  ~~~~^~~~^~~~~^ (gráfico histórico)  |
+--------------------------------------+
| RAM · 12,8 / 31,8 GiB         40,2%  |
|  [█████░░░░░░░░░░]   Livre: 19,0 GiB |
+--------------------------------------+
```

---

### Tela 4 — Dashboard "Painel de Mesa" (Modo Paisagem / Tablet — Tela Cheia)
**Proporção sugerida:** Paisagem `16:9` (ex.: `1920×1080` ou `1280×720`) — **tela mais icônica do app!**

**Princípio:** **ZERO rolagem**. Tudo visível de relance a 70 cm de distância.
- **Faixa superior ultrafina (`36–40dp`):** `● DRAGON` · `4 ms` · `1,0 s` · botão sair da tela cheia / ajustes.
- **Grade 2×2 equilibrada (ou 3 colunas assimétricas):**
  - **Superior Esquerdo — FPS / Frame:** Número extragrande (`75 FPS`), `1% Low 69`, `13,3 ms`, nome do jogo, API e gráfico largo de frametime/FPS.
  - **Superior Direito — GPU:** Uso % + gauge/barra, Temp Edge & Hotspot em destaque, Clock, Power, Fan RPM e barra de VRAM.
  - **Inferior Esquerdo — CPU:** Uso % + gráfico, Clock, Temp/Power (se presentes) e mini-barras das threads ou cores.
  - **Inferior Direito — RAM + Resumo Rápido:** Uso % de RAM, `12,8 / 31,8 GiB`, gráfico de RAM e status da captura/intervalo.

```text
+-------------------------------------------------------------------+
| ● DRAGON · Online · 4 ms                   Intervalo: 1,0s  [⚙]  |
+---------------------------------+---------------------------------+
| FRAME · Cyberpunk2077.exe [DX12]| GPU · RX 6750 XT         [AMD]  |
|   75 FPS   69 1%L   13,3 ms     |   64%     58°C   HS 66°C        |
|   ~~~~^~~~^~~~~^~~~^~~~~^~~~    |   2410MHz · 145W · 0 RPM        |
|                                 |   VRAM [█████░░░░░] 4,8/12 GiB  |
+---------------------------------+---------------------------------+
| CPU · Xeon E5-2690 v3  12C/24T  | MEMÓRIA RAM                     |
|   28%      2,64 GHz             |   40,2%    12,8 / 31,8 GiB      |
|   ~~~~^~~~~^~~~~^~~~~^~~~~~~    |   [█████░░░░░░░░░░]             |
|   Threads: ||||▌||▌||||▌||▌|||  |   Livre: 19,0 GiB  ~~~~~~~^~~~  |
+---------------------------------+---------------------------------+
```

---

### Tela 5 — Estados Secundários (Importante validar visualmente!)
Não precisa criar uma tela separada para cada um, mas vale gerar/desenhar ao menos **1 imagem de referência** ou variação mostrando:
1. **Sem jogo detectado (`frame.active = false`):** cartão Frame compacto e discreto exibindo *"Nenhum jogo em execução"* + subtexto *"Captura de FPS parada (sem jogo detectado)"*, sem números falsos (`--`).
2. **Banner de reconexão / dados velhos:** faixa discreta logo abaixo do header (`Reconectando ao PC em 4 s...` com botão `Tentar agora`) e métricas suavemente esmaecidas.
3. **CPU sem sensor de temperatura/energia:** cartão CPU ajustado organicamente exibindo apenas Uso %, Clock, Cores/Threads e gráfico (sem espaços vazios nem `0°C`).

---

### Tela 6 — Configurações e Gerenciar PC
**Proporção:** Retrato `9:19.5` (ou Bottom Sheet / Dialog limpo).

**Grupos de opções:**
1. **Taxa de Atualização (Intervalo):** chips selecionáveis `0,5 s`, `0,75 s`, `1,0 s`, `1,5 s`, `2,0 s` + nota explicativa quando outro dispositivo na rede está impondo um intervalo menor (`Efetivo no PC: 0,5 s`).
2. **Exibição e Bateria:**
   - Switch: **Manter tela ligada** (ideal para painel de mesa)
   - Switch: **Tela cheia automática em paisagem**
   - Switch: **Modo economia de bateria** (sugere `1,5 s` ou `2,0 s` e pausa em segundo plano)
3. **Sobre o PC Conectado:**
   - Nome (`DRAGON`), Endereço (`192.168.0.30:47800`), Versão desktop (`0.2.0`), Protocolo (`v1 / schema 1`), Nome deste dispositivo no PC (`Galaxy Tab Mesa`).
4. **Zona de Ação:**
   - Botão outline vermelho: **"Esquecer este PC"** (executa `unpair` e remove o token salvo).

---

## 4. Checklist de Imagens Recomendadas

Para guiar o desenvolvimento das Fases 3, 4 e 5 com precisão máxima, recomendo criar **5 imagens essenciais** (e 2 opcionais):

- [ ] **Img 1 (Essencial):** Dashboard Principal — Retrato (Celular) com jogo ativo.
- [ ] **Img 2 (Essencial):** Dashboard "Painel de Mesa" — Paisagem (Tablet/Celular deitado, sem rolagem).
- [ ] **Img 3 (Essencial):** Tela Inicial "Meus PCs" (com PC salvo + PC descoberto via mDNS).
- [ ] **Img 4 (Essencial):** Tela de Pareamento (QR Code ou PIN 6 dígitos + IP manual).
- [ ] **Img 5 (Essencial):** Tela de Configurações / Seletor de Intervalo + "Esquecer PC".
- [ ] **Img 6 (Opcional):** Dashboard com expansão de **CPU por Thread** (grade de 16–24 threads) e estado **Sem jogo detectado**.
- [ ] **Img 7 (Opcional):** Ícone do app (**NyFusion Mobile**) em estilo minimalista geométrico escuro + acento ciano/âmbar.

---

## 5. Prompts Prontos para Gerar Imagens de Referência (Opcional)

Se quiser gerar rascunhos visuais rapidamente com alguma ferramenta de imagem/UI (como Stitch, Midjourney, Gemini Image ou Figma AI), você pode colar e adaptar os prompts abaixo:

### Prompt 1 — Dashboard Retrato (Celular)
> Mobile app UI design for "NyFusion Mobile", a real-time PC hardware telemetry monitor over LAN. Dark mode telemetry theme (#0B0E14 background, #131822 cards with crisp 1px #263042 borders, flat high-contrast design, no heavy blur or glassmorphism). Top bar showing green online dot, "DRAGON · 4 ms", interval chip "1.0s", fullscreen and settings icons. Four stacked telemetry cards with bold tabular monospace numbers and clean thin sparkline line charts: 1) Amber accent "FRAME · Cyberpunk2077.exe" with DX12 pill, huge "75 FPS", "69 1% LOW", "13.3 ms"; 2) Cyan accent "CPU · Xeon E5-2690 v3 12C/24T" with "28%", progress bar, "2.64 GHz", sparkline, and "View 24 threads" toggle; 3) Emerald green accent "GPU · Radeon RX 6750 XT" with "64%", "58°C (HS 66°C)", "2410 MHz · 145 W · 0 RPM (Zero-RPM)", VRAM bar "4.8 / 12.0 GiB"; 4) Violet accent "RAM" with "40.2%", "12.8 / 31.8 GiB". Crisp modern Android UI, Portuguese labels, ultra-legible hierarchy.

### Prompt 2 — Painel de Mesa Paisagem (Tablet / Celular deitado)
> Landscape tablet dashboard UI design (16:9) for "NyFusion Mobile", used as a dedicated desk PC hardware monitor next to a gaming monitor. Deep dark theme (#0B0E14 background, #131822 crisp bordered cards, zero scrolling, flat high-contrast style optimized for legacy and modern Android). Ultra-thin top status bar: "DRAGON · Online · 4 ms" and "1.0s". Balanced 2x2 grid with oversized tabular numbers readable from 70cm away: Top-Left Amber FPS card ("75 FPS", "69 1% Low", "13.3 ms", "Cyberpunk2077.exe · DX12", live frametime sparkline); Top-Right Emerald GPU card ("RX 6750 XT", "64%", "58°C / HS 66°C", "2410 MHz", "145 W", "0 RPM", VRAM bar "4.8/12 GiB"); Bottom-Left Cyan CPU card ("28%", "2.64 GHz", live usage sparkline, compact 24-thread mini vertical bar equalizer); Bottom-Right Violet RAM card ("40.2%", "12.8 / 31.8 GiB", free "19.0 GiB", sparkline). Clean, sharp, professional PC hardware dashboard in Portuguese.

### Prompt 3 — Meus PCs + Pareamento (Lado a lado)
> Two clean dark-mode Android app UI screens side by side for "NyFusion Mobile" (PC hardware monitor, #0B0E14 background, #131822 bordered cards, cyan #38BDF8 primary accent, Portuguese UI). Left screen "Meus PCs": saved PC card "DRAGON (192.168.0.30:47800 · Online)" with "Conectar" button, section "Encontrados na rede local" with "NOTEBOOK-DEV" and "Parear" button, bottom CTA "Escanear QR Code" and "IP / PIN". Right screen "Parear com PIN": PC host summary, 6-digit grouped PIN boxes "248 913", editable device name field "Tablet da Mesa", primary button "Parear e Conectar". Clean flat Material 3 dark style, no blur effects.

---

## 6. Como Usar Suas Imagens Depois

Quando criar as imagens, salve-as em `docs/ui-mockups/` (ex.: `01-meus-pcs.png`, `02-pareamento.png`, `03-dashboard-retrato.png`, `04-painel-mesa-paisagem.png`, `05-configuracoes.png`) ou envie diretamente aqui no chat. A partir delas, extrairemos os tokens exatos de cores, tipografia, espaçamentos e proporções para construir as telas das **Fases 3, 4 e 5** em XML + Canvas mantendo compatibilidade total com o Android 4.2+.
