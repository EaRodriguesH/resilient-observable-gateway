# resilient-observable-gateway

> **Português (BR)** | **[English version below](#english-version)**

Gateway/BFF em Java 17 + Spring Boot 3.5 multi-módulo para demonstrar **resiliência de microserviços** (Resilience4j) e **observabilidade de ponta a ponta** (OpenTelemetry, Micrometer/Prometheus, logs estruturados ECS e `X-Correlation-Id`), com suíte **100% offline (52 testes)** via `MockWebServer` e stack opcional de observabilidade via Docker Compose.

## Arquitetura

```mermaid
flowchart LR
    Client["Cliente / API Caller"] -->|X-Correlation-Id / Idempotency-Key| Edge["edge-bff (:8080)\nResilience4j + Idempotency + Stale Cache"]
    Edge -->|CB + Retry + Timeout + Bulkhead| Pricing["pricing-service (:8081)\nCatalog + Chaos Engine"]
    Edge -->|CB + Retry/Write + Timeout + Bulkhead| Inventory["inventory-service (:8082)\nStock + Reservations + Chaos Engine"]
    Edge -.->|OTLP HTTP :4318| OTel["OTel Collector (opcional)"]
    Pricing -.->|OTLP HTTP :4318| OTel
    Inventory -.->|OTLP HTTP :4318| OTel
    Prom["Prometheus (:9090)"] -.->|/actuator/prometheus| Edge
    Prom -.->|/actuator/prometheus| Pricing
    Prom -.->|/actuator/prometheus| Inventory
    Grafana["Grafana (:3000)"] -.-> Prom
```

## Módulos

| Módulo | Porta padrão | Responsabilidade |
| --- | --- | --- |
| `common-observability` | lib | Filtro `X-Correlation-Id`, contratos DTO compartilhados, `ChaosEngine` determinístico e `AdminKeyGuard` (comparação em tempo constante) |
| `pricing-service` | `8081` | Catálogo de preços em centavos (`USD`) + `/internal/chaos` protegido por `X-Admin-Key` |
| `inventory-service` | `8082` | Estoque por SKU, reserva atômica (`POST /api/v1/inventory/{sku}/reserve`, retorna `409` sem saldo) + `/internal/chaos` |
| `edge-bff` | `8080` | Agregação paralela `GET /api/v1/catalog/{sku}` com fallback degradado explícito, `POST /api/v1/reservations` idempotente, `GET /api/v1/resilience/summary`, RFC 7807 `ProblemDetail` e métricas Prometheus |

## Padrões implementados

- **Circuit Breaker:** janela deslizante configurável; erros de negócio (`404`, `409`) são ignorados e nunca abrem o disjuntor.
- **Retry com Exponential Backoff + Jitter:** aplicado apenas em leituras (`GET`) para falhas transitórias (`5xx`, rede, timeout). Falhas de fail-fast (`CIRCUIT_OPEN`, `BULKHEAD_FULL`) nunca são retentadas para não inflar latência nem pressão.
- **TimeLimiter & Bulkhead:** timeout por chamada downstream e limite de concorrência isolado por serviço (`pricing` e `inventory`).
- **Fallback degradado explícito:** nunca inventa preço nem estoque. Se `pricing` falhar após já ter respondido antes, serve o último preço dentro do TTL marcando `priceStatus: "STALE_CACHE"`, `degraded: true` e header `X-Gateway-Degraded: true`; sem cache, retorna `UNAVAILABLE_FALLBACK` com valor `null`. Se ambos os downstreams falharem sem cache, retorna `503 Service Unavailable` em `ProblemDetail`.
- **Idempotência em `POST /api/v1/reservations`:** exige `Idempotency-Key`, calcula SHA-256 canônico (`sku:quantity`), faz replay (`200 OK` + `X-Idempotency-Replayed: true`) sem chamar downstreams de novo e retorna `409 Conflict` se a mesma chave for reutilizada com payload diferente.
- **Observabilidade:** logs JSON ECS, `X-Correlation-Id` propagado para os downstreams e incluído nos erros `ProblemDetail`, tracing W3C via Micrometer + OpenTelemetry, `/actuator/health/liveness`, `/actuator/health/readiness` e `/actuator/prometheus`.

## ADRs curtos

- **ADR-01 — Idempotência ponta a ponta sem retry cego em escrita (`POST /reserve`):** o `edge-bff` protege a escrita com Circuit Breaker, Bulkhead e TimeLimiter sem retry automático, e propaga o header `Idempotency-Key` ao `inventory-service`, que deduplica reservas por chave. Assim, mesmo que um timeout aconteça depois da baixa de estoque no downstream, o cliente pode retentar com a mesma `Idempotency-Key` sem duplicar a reserva.
- **ADR-02 — Fallback explícito em vez de dados fabricados:** em sistemas financeiros/catálogo, inventar preço `0` ou estoque `true` mascara falhas. O contrato expõe `degraded`, `priceStatus`, `inventoryStatus` e `degradedReasons`.
- **ADR-03 — Composição programática do Resilience4j:** o `ResilientExecutor` compõe `Retry -> CircuitBreaker -> Bulkhead -> TimeLimiter` explicitamente no código, evitando surpresas de ordem de proxies AOP e propagando `MDC` para o pool assíncrono.
- **ADR-04 — Armazenamento limitado em memória:** `IdempotencyStore` e `StalePriceCache` usam TTL e teto de entradas (`maxEntries`) para manter o projeto autocontido sem banco externo, com escopo de instância única claramente documentado.

## Como rodar os testes (100% offline)

Requer JDK 17+ (testado com JDK 21 e `--release 17`):

```powershell
.\mvnw.cmd clean verify
```

```bash
./mvnw clean verify
```

Total: **52 testes** (`common-observability`: 12, `pricing-service`: 6, `inventory-service`: 8, `edge-bff`: 26), sem Docker nem serviços externos.

## Exemplos em PowerShell 5.1 (executados localmente)

Suba os 3 serviços em terminais separados após `.\mvnw.cmd clean package -DskipTests`:

```powershell
$env:CHAOS_ADMIN_API_KEY = "demo-local-key"
java -jar .\pricing-service\target\pricing-service-1.0.0.jar
java -jar .\inventory-service\target\inventory-service-1.0.0.jar
java -jar .\edge-bff\target\edge-bff-1.0.0.jar
```

Em outro terminal PowerShell 5.1:

```powershell
# 1. Consulta normal (LIVE) com X-Correlation-Id
Invoke-RestMethod -Uri "http://localhost:8080/api/v1/catalog/SKU-KEYBOARD" `
  -Headers @{ "X-Correlation-Id" = "demo-ps-01" }

# 2. Injeta 100% de erro 503 no pricing-service
$chaos = @{ enabled = $true; latencyMs = 0; latencyJitterMs = 0; failureRate = 1.0; failureStatus = 503; forceNextFailures = 0 } | ConvertTo-Json
Invoke-RestMethod -Method Put -Uri "http://localhost:8081/internal/chaos" `
  -Headers @{ "X-Admin-Key" = "demo-local-key" } -ContentType "application/json" -Body $chaos

# 3. Gateway responde degradado usando STALE_CACHE e abre o Circuit Breaker
Invoke-RestMethod -Uri "http://localhost:8080/api/v1/catalog/SKU-KEYBOARD"
Invoke-RestMethod -Uri "http://localhost:8080/api/v1/resilience/summary" | ConvertTo-Json -Depth 5

# 4. Reseta chaos e aguarda janela OPEN -> HALF_OPEN (5s)
Invoke-RestMethod -Method Delete -Uri "http://localhost:8081/internal/chaos" `
  -Headers @{ "X-Admin-Key" = "demo-local-key" }
Start-Sleep -Seconds 6

# 5. Reserva idempotente (1a chamada = 201, 2a com mesma chave = 200 replay)
$body = @{ sku = "SKU-KEYBOARD"; quantity = 2 } | ConvertTo-Json
$r1 = Invoke-WebRequest -UseBasicParsing -Method Post -Uri "http://localhost:8080/api/v1/reservations" `
  -Headers @{ "Idempotency-Key" = "demo-res-01" } -ContentType "application/json" -Body $body
$r2 = Invoke-WebRequest -UseBasicParsing -Method Post -Uri "http://localhost:8080/api/v1/reservations" `
  -Headers @{ "Idempotency-Key" = "demo-res-01" } -ContentType "application/json" -Body $body
$r1.StatusCode, $r1.Headers["X-Idempotency-Replayed"]
$r2.StatusCode, $r2.Headers["X-Idempotency-Replayed"]
```

## Stack opcional de observabilidade (Docker Compose)

```powershell
$env:GRAFANA_ADMIN_PASSWORD = "change-me-local"
docker compose up -d
```

- Prometheus: `http://localhost:9090`
- Grafana: `http://localhost:3000` (dashboard `Resilient Observable Gateway - Overview` provisionado automaticamente)
- OTel Collector (OTLP HTTP): `http://localhost:4318` (habilite nos serviços Java com `OTEL_EXPORT_ENABLED=true`)

## Limitações honestas

- **Estado em memória:** estoque, cache de preços e chaves de idempotência ficam em memória por instância; em produção multi-réplica exigiriam Redis/PostgreSQL compartilhado.
- **End-to-end com Docker Compose:** `docker compose config` foi validado, mas a subida real de Prometheus/Grafana/OTel Collector é opcional e não faz parte da suíte de testes offline.
- **Exportação OTLP desligada por padrão (`OTEL_EXPORT_ENABLED=false`):** evita ruído de conexão recusada quando o collector não está rodando localmente.
- **Endpoints Actuator abertos localmente:** `/actuator/prometheus` e `/actuator/metrics` não exigem autenticação neste projeto (e `health.show-details: when_authorized` só diferencia usuários autenticados quando o Spring Security está habilitado). Em produção, restrinja `/actuator/**` à rede interna ou proteja com Spring Security.
- **Endpoints `/internal/chaos`:** ficam desabilitados por padrão (`403`) se `CHAOS_ADMIN_API_KEY` não for definida; destinam-se apenas a demonstração e testes controlados.

---

<a id="english-version"></a>
# English Version

Multi-module Java 17 + Spring Boot 3.5 gateway/BFF showcasing **microservice resilience** (Resilience4j) and **end-to-end observability** (OpenTelemetry, Micrometer/Prometheus, ECS structured logs, `X-Correlation-Id`), backed by **52 offline tests** using `MockWebServer` plus an optional Docker Compose observability stack.

## Highlights

- **Resilience4j chain:** `Retry` (exponential backoff + jitter on reads only) -> `CircuitBreaker` (ignores business `404`/`409`) -> `Bulkhead` -> `TimeLimiter`.
- **Explicit degraded fallback:** serves bounded `STALE_CACHE` when `pricing-service` fails after a prior quote, or `UNAVAILABLE_FALLBACK` with `null` fields and `X-Gateway-Degraded: true`. Never fabricates prices or stock.
- **Idempotent `POST /api/v1/reservations`:** validates `Idempotency-Key`, hashes canonical request (`sku:quantity` via SHA-256), replays `200 OK` (`X-Idempotency-Replayed: true`) without re-calling downstreams, and returns `409 Conflict` on payload mismatch.
- **Observability:** ECS JSON logs, `X-Correlation-Id` propagation, W3C tracing via OpenTelemetry, RFC 7807 `ProblemDetail`, Kubernetes probes (`/actuator/health/liveness`, `/actuator/health/readiness`), and `/actuator/prometheus`.

## Run Tests

```bash
./mvnw clean verify
```

Runs all 52 tests across `common-observability` (12), `pricing-service` (6), `inventory-service` (8), and `edge-bff` (26) completely offline.

## Honest Limitations

- In-memory state (`IdempotencyStore`, `StalePriceCache`, and stock catalog) is single-instance only; multi-replica deployments require shared storage (e.g., PostgreSQL/Redis).
- OTLP trace export defaults to `false` (`OTEL_EXPORT_ENABLED=false`) so local runs stay clean without a collector.
- `/internal/chaos` endpoints are disabled (`403`) unless `CHAOS_ADMIN_API_KEY` is explicitly configured.
- Optional Docker Compose stack syntax is validated (`docker compose config`), while automated tests remain 100% offline with `MockWebServer`.
