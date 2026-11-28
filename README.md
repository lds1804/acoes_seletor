# Lynch Screener

Aplicativo Android **100% offline-first** (zero backend) para coletar indicadores
fundamentalistas de ações do **Brasil (B3)** e dos **EUA (S&P 500)**, rodar
atualizações incrementais em background e ranquear as empresas segundo a
metodologia de **Peter Lynch**.

## Stack

Kotlin · Jetpack Compose (Material 3) · Navigation Compose · MVVM + Repository ·
Coroutines/StateFlow · Room · WorkManager · OkHttp + Jsoup · kotlinx-serialization ·
DI manual (AppContainer).

## Estrutura (Etapa 1)

```
app/src/main/java/com/lynchscreener/
├── LynchScreenerApp.kt
├── data/local/
│   ├── AppDatabase.kt
│   ├── entity/      (assets, fundamentals, portfolio_positions)
│   └── dao/         (AssetDao, FundamentalsDao, PortfolioPositionDao)
└── domain/
    ├── model/       (Market, LynchCategory, Financials, LynchScore, ScoreComponent)
    └── LynchScoringEngine.kt   ← 100% testável, sem dependências Android
```

## Construir

```bash
# Com Gradle 8.11+ (ou via Android Studio / GitHub Actions):
gradle testDebugUnitTest
gradle assembleDebug
```

## Funcionalidades principais

- **Ranking B3 & S&P 500:** score de 0 a 100 segundo a metodologia GARP de Peter Lynch, deduplicação automática de classes (ON/PN/Unit e classes US), filtro por categoria Lynch (*Fast Grower*, *Stalwart*, *Asset Play*, *Turnaround*, etc.), selos de alerta e exportação em Markdown.
- **Contabilidade consistente:** múltiplos da B3 ancorados na fatia dos controladores e janela TTM de 4 trimestres (DFP + ITR da CVM), ajuste automático de composição de *Units* e suporte a exercícios sociais fora do ano-calendário. Nos EUA, extração XBRL 10-K/10-Q da SEC EDGAR com dividendos anualizados.
- **Carteira & Gatilhos de Saída:** acompanhamento de posições em BRL e USD, retorno acumulado, comparação de peso atual vs. peso-alvo e alertas automáticos quando P/L ou P/VP rompem os gatilhos definidos ou a ação vira *Value Trap*.
- **Aparência e Sincronização:** temas Escuro, Claro e Sistema; filas incrementais no WorkManager com atualização dinâmica de restrições (Wi-Fi / carregador).

## SEC / CVM User-Agent

O `User-Agent` da SEC exige um contato identificável. Configure via propriedade Gradle `-Psec.contact=seu@email.com` ou variável de ambiente `SEC_CONTACT_EMAIL` (usada também por `tools/build_sp500_universe.py`).

## Convenções importantes

- **Ratios são frações:** `roe`, `roic`, `dividendYield`, `cagr5y` e
  `netCashToMarketCap` são armazenados como `0.15 == 15%`.
- **PEGY** = P/L ÷ (crescimento% + DY%), com denominador em pontos percentuais.
- **Bancos/seguradoras** não são penalizados por dívida (peso redistribuído para
  ROE, P/VP, P/L e DY).
