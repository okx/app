# App Payment Protocol — Hybrid Model (Intent + Constraint 混合架构)

> 版本：v0.1 (Draft)
> 创建时间：2026-05-12
> 作者：OKG AI Payment Team
> 状态：竞争性设计方案 (与纯 Intent / 纯 Constraint 方案并行评审)
> 关联文档：
> - `OkPay_协议技术方案.md`（OkPay 协议参考）
> - `a2a-pay-protocol-spec-v1.md`（A2A-Pay IM-Native 协议参考）
> - `a2a-pay-field-spec.md`（字段规范参考）

---

## 目录

- [1. 设计哲学与动机](#1-设计哲学与动机)
- [2. 协议架构](#2-协议架构)
- [3. 核心数据结构](#3-核心数据结构)
  - [3.1 Constraint 原语（底层）](#31-constraint-原语底层)
  - [3.2 PaymentIntent 预设（语义层）](#32-paymentintent-预设语义层)
  - [3.3 PaymentOffer](#33-paymentoffer)
  - [3.4 PayAuthorization](#34-payauthorization)
  - [3.5 PayExecution](#35-payexecution)
  - [3.6 PayReceipt](#36-payreceipt)
  - [3.7 AccessProof](#37-accessproof)
  - [3.8 退款结构体](#38-退款结构体)
- [4. Intent ↔ Constraint 映射规范](#4-intent--constraint-映射规范)
- [5. 付款方式与场景示例](#5-付款方式与场景示例)
- [6. HTTP 传输层](#6-http-传输层)
- [7. 与 x402 / MPP / AP2 / 纯Intent / 纯Constraint 的对比](#7-与-x402--mpp--ap2--纯intent--纯constraint-的对比)
- [8. 安全模型](#8-安全模型)
- [9. 优势与局限](#9-优势与局限)
- [10. 附录](#10-附录)

---

## 1. 设计哲学与动机

### 1.1 为什么需要混合模型？

在 AI Agent 支付协议的设计空间中，存在两种根本性的建模范式：

**Intent 模式（意图模式）**：以预定义的业务模板为核心。开发者声明"我要做一笔订阅支付"，协议提供 `SubscriptionIntent` 结构体，填入金额、周期、最大期数等字段即可。这是 x402 的路径——简单、直觉、开发者友好，但 **表达力有上限**。当一个新的业务场景出现时（比如"先免费试用 3 天，之后每周扣费，但第一个月打五折，且仅限周一到周五可用"），没有对应的 Intent 模板就无法表达。

**Constraint 模式（约束模式）**：以可组合的授权原语为核心。开发者不声明业务意图，而是组合一组约束条件："单次最多扣 X"、"总预算不超过 Y"、"只能在时间窗口 A~B 内执行"、"每周期最多 Z 次"。这是 AP2 (Agent Payment Protocol) 的路径——极度灵活、Agent 原生，但 **心智负担高**。一个传统 Web 开发者想做"月付 $9.99 订阅"，不应该被迫组装 5 个 Constraint。

**核心洞察：两种模式不是互斥的，而是同一事物的不同抽象层。**

```
┌─────────────────────────────────────────────────────┐
│  Intent 是 Constraint 组合的语义糖                      │
│  Constraint 是 Intent 的底层实现原语                     │
│  它们的关系 ≈ SQL 与关系代数 / React JSX 与 createElement │
└─────────────────────────────────────────────────────┘
```

### 1.2 双入口设计原则

混合模型的核心设计原则是 **"Intent as Sugar, Constraint as Primitive"**：

| 原则 | 含义 |
|---|---|
| **Constraint 是底层** | 所有支付授权最终都求值为一组 Constraint 集合 |
| **Intent 是语义糖** | 每个 Intent 有确定性的 Constraint 展开规则，是"预设的约束组合" |
| **底层求值统一** | Facilitator 只需实现一套 Constraint 求值引擎 |
| **双入口共存** | 开发者可以选择 Intent 入口或 Constraint 入口，不强制二选一 |
| **Constraint 覆盖 Intent** | 当同时提供 intent 和 constraints 时，constraints 具有优先权 |

### 1.3 从现有协议学到的经验

| 协议 | 学到的经验 | 不足之处 |
|---|---|---|
| **x402** | Intent 模板对传统开发者极友好；HTTP 402 原生集成优雅 | 场景固定，新增场景需改协议；Agent 自主决策难表达 |
| **AP2** | Constraint 组合极灵活；Agent 可自主构造授权范围 | 上手门槛高；简单场景过于复杂；缺乏业务语义 |
| **MPP** | 协议可扩展性设计（scheme 注册机制）| 把签名方式和业务意图绑死 |
| **OkPay v1** | Intent/Credential 解耦是正确方向 | 只有 Intent 入口，缺少底层原语 |

### 1.4 目标用户画像

| 用户类型 | 使用路径 | 典型场景 |
|---|---|---|
| **传统 Web 开发者** | Intent 入口 | "我要做月付订阅"、"我要做一次性支付" |
| **Agent 框架开发者** | Constraint 入口 | "Agent 有 $50 预算，每次最多花 $5，仅限这 3 个供应商" |
| **高级开发者** | 混合使用 | 先用 Intent 快速原型，再用 Constraint 微调 |
| **协议演进者** | 先 Constraint，后 Intent | 新场景先用 Constraint 表达，成熟后提升为 Intent 模板 |

### 1.5 与 OkPay v1 的关系

本协议是 OkPay 的演进版本。保留 OkPay 的核心设计决策（Intent/Credential 解耦、四层分离、传输层无关），在此基础上新增 Constraint 底层和双入口架构：

```
OkPay v1:
  PaymentOffer(intent) → PaymentMandate(credential) → PaymentReceipt

Hybrid v1:
  PaymentOffer(intent? + constraints?) → PayAuthorization(scope, intent? | constraints?)
    → PayExecution(credential) → PayReceipt(consumed)
```

关键变化：
- `PaymentMandate` 拆分为 `PayAuthorization`（授权范围）和 `PayExecution`（执行凭证）
- `PaymentOffer` 同时支持 intent 和 constraints 两个入口
- 新增 Constraint 求值引擎规范
- 新增 Intent ↔ Constraint 映射规范

---

## 2. 协议架构

### 2.1 双层数据流

协议分为两层，共享同一条执行管线：

```
╔═══════════════════════════════════════════════════════════════╗
║  Layer 2: Intent 语义层 (面向传统开发者)                         ║
║                                                               ║
║  PaymentIntent ──────────────────────────────────────────┐    ║
║  (exact/subscription/channel/metered/escrow)              │    ║
║                                                           │    ║
║  ┌─── 自动展开 (deterministic expansion) ──────────────┐  │    ║
║  │                                                      │  │    ║
║  ▼                                                      │  │    ║
╠═══════════════════════════════════════════════════════════╪══╪══╣
║  Layer 1: Constraint 底层 (面向 Agent / 高级场景)          │  │    ║
║                                                           │  │    ║
║  Constraint[]  ◄──────────────────────────────────────────┘  │    ║
║  (amount_max, total_budget, amount_per_period, ...)          │    ║
║                                                              │    ║
║  ┌──────────┐   ┌──────────────┐   ┌────────────┐           │    ║
║  │PayAuthor-│──▶│ PayExecution │──▶│ PayReceipt │           │    ║
║  │ization   │   │  (链上执行)   │   │ (执行凭证)  │           │    ║
║  │(scope +  │   │              │   │            │           │    ║
║  │constr[]) │   └──────────────┘   └────────────┘           │    ║
║  └──────────┘                                               │    ║
╚═════════════════════════════════════════════════════════════╪══╝
                                                              │
                                            两层共享同一执行管线 ─┘
```

### 2.2 核心创新：PayAuthorization 的双入口

`PayAuthorization` 是混合模型最关键的数据结构。它接受 **Intent 或 Constraints** 两种入口之一（或同时提供）：

```typescript
interface PayAuthorization {
  // === 协议元数据 ===
  protocol: "app-hybrid/1";
  authorizationId: string;           // UUIDv7

  // === 授权范围 ===
  scope: "single" | "bounded";

  // === 双入口（二选一或同时提供） ===
  intent?: PaymentIntent;            // 语义层入口：预设业务模板
  constraints?: Constraint[];        // 底层入口：可组合授权原语

  // === 网络与资产 ===
  network: ChainRef;
  asset: AssetRef;

  // === 参与方 ===
  payer: PartyRef;
  payee: PartyRef;

  // === 时效 ===
  validBefore: number;               // Unix timestamp
  createdAt: number;                 // Unix timestamp

  // === 签名 ===
  signature: string;                 // Payer 签名
  signingMethod: SigningMethod;      // 签名方式
}
```

**入口规则：**

| 提供的字段 | 行为 | 典型用户 |
|---|---|---|
| 仅 `intent` | 自动展开为等价 `constraints[]`，走统一求值 | 传统开发者 |
| 仅 `constraints` | 直接走 Constraint 求值引擎 | Agent / 高级开发者 |
| 同时提供 `intent` + `constraints` | `constraints` 优先，`intent` 仅作语义标注 | 高级场景：需要业务语义但又要微调约束 |
| 都不提供 | ❌ 协议错误，拒绝 | — |

### 2.3 完整数据流

```mermaid
sequenceDiagram
    participant Seller as Seller / API
    participant Buyer as Buyer / Agent
    participant Fac as Facilitator
    participant Chain as Blockchain

    Note over Seller: 生成报价（可用 intent 或 constraints）
    Seller->>Buyer: PaymentOffer { intent?, constraints?, ... }

    alt Intent 入口
        Note over Buyer: 用户选择 intent 路径
        Buyer->>Buyer: 构建 PayAuthorization { intent: SubscriptionIntent }
    else Constraint 入口
        Note over Buyer: Agent 自主决策，直接组装约束
        Buyer->>Buyer: 构建 PayAuthorization { constraints: [...] }
    end

    Buyer->>Buyer: 签名授权
    Buyer->>Fac: PayAuthorization

    Note over Fac: 统一处理流程
    Fac->>Fac: 如果是 intent → 展开为 constraints
    Fac->>Fac: Constraint 求值引擎验证
    Fac->>Fac: 构建 PayExecution

    Fac->>Chain: 提交链上交易
    Chain-->>Fac: 交易确认

    Fac->>Buyer: PayReceipt { consumed, remaining }
    Fac->>Seller: PayReceipt

    opt 持续访问
        Buyer->>Buyer: 构造 AccessProof (receiptId + accessTokenId + 钱包签名)
        Buyer->>Seller: AccessProof (后续请求)
    end
```

### 2.4 角色定义

| 角色 | 职责 | 关键能力 |
|---|---|---|
| **Seller (Payee)** | 生成 PaymentOffer；提供受保护资源；验证 AccessProof | 可选择 Intent 或 Constraint 方式报价 |
| **Buyer (Payer)** | 审核 Offer；签名 PayAuthorization；构造 AccessProof 访问资源 | 可以是人类 / 钱包 / Agent |
| **Facilitator** | 验证 PayAuthorization；展开 Intent→Constraints；执行链上交易；发放 PayReceipt | 核心角色，维护 Constraint 求值引擎和 Intent 展开器 |
| **Blockchain** | 最终结算层；不可篡改的交易记录 | EVM 兼容链 |
| **Evaluator** (可选) | 特定 Constraint 的外部判定者（如 Escrow 的验收方） | 第三方仲裁 |

### 2.5 scope 语义

`scope` 字段定义授权的粒度，决定了 Constraint 求值的方式：

| scope | 含义 | 典型场景 | Constraint 求值方式 |
|---|---|---|---|
| `single` | 一次性授权，执行一次后作废 | exact、metered、escrow | 所有 Constraint 一次性验证 |
| `bounded` | 有限期多次授权，在约束范围内可多次执行 | subscription、channel | 每次执行前检查累计消耗是否在约束范围内 |

---

## 3. 核心数据结构

### 3.1 Constraint 原语（底层）

Constraint 是 Hybrid 协议的底层基石。每个 Constraint 是一个独立的授权约束条件，多个 Constraint 组合形成完整的授权范围。

#### 3.1.1 Constraint Tagged Union

```typescript
/**
 * Constraint 是 Hybrid 协议的底层原语。
 * 每个 Constraint 描述一个独立的授权约束维度。
 * 多个 Constraint 之间是 AND 关系——全部满足才允许执行。
 */
type Constraint =
  | { kind: "amount_max";          amount_max: AmountMaxConstraint }
  | { kind: "total_budget";        total_budget: TotalBudgetConstraint }
  | { kind: "amount_per_period";   amount_per_period: AmountPerPeriodConstraint }
  | { kind: "execution_window";    execution_window: ExecutionWindowConstraint }
  | { kind: "execution_count";     execution_count: ExecutionCountConstraint }
  | { kind: "rate_limit";          rate_limit: RateLimitConstraint }
  | { kind: "allowed_payees";      allowed_payees: AllowedPayeesConstraint }
  | { kind: "custom";              custom: CustomConstraint };
```

#### 3.1.2 AmountMaxConstraint — 单次金额上限

```typescript
/**
 * 约束单次执行的最大金额。
 * 对于 exact 支付，amount 和 maxAmount 相同即可表达精确扣款。
 * 对于 metered 支付，maxAmount 是单次请求的价格天花板。
 */
interface AmountMaxConstraint {
  maxAmount: string;               // 单次上限, atomic units (uint256 string)
  minAmount?: string;              // 可选单次下限 (防止恶意小额多次攻击)
}
```

**求值规则：**
```
evaluate(constraint, execution):
  IF execution.amount > constraint.maxAmount → REJECT("单次金额超限")
  IF constraint.minAmount AND execution.amount < constraint.minAmount → REJECT("单次金额低于下限")
  ELSE → PASS
```

#### 3.1.3 TotalBudgetConstraint — 总预算上限

```typescript
/**
 * 约束授权周期内的累计总消耗。
 * 跨所有执行累计，一旦耗尽则授权失效。
 * 这是 Agent 自主消费的"安全阀"。
 */
interface TotalBudgetConstraint {
  totalAmount: string;             // 总预算, atomic units
  consumed?: string;               // 已消耗金额 (Facilitator 维护, 初始为 "0")
}
```

**求值规则：**
```
evaluate(constraint, execution, state):
  currentConsumed = state.totalConsumed + execution.amount
  IF currentConsumed > constraint.totalAmount → REJECT("总预算超限")
  ELSE → PASS, 更新 state.totalConsumed = currentConsumed
```

#### 3.1.4 AmountPerPeriodConstraint — 周期金额上限

```typescript
/**
 * 约束每个时间周期内的累计消耗。
 * 适用于订阅、周期性预算控制。
 * 周期重置时计数器清零。
 */
interface AmountPerPeriodConstraint {
  maxAmountPerPeriod: string;      // 每周期上限, atomic units
  periodSeconds: number;           // 周期长度 (秒)
  periodAnchor?: number;           // 可选：周期起始锚点 (Unix timestamp)
                                   // 默认以授权创建时间为锚点
}
```

**求值规则：**
```
evaluate(constraint, execution, state):
  currentPeriod = floor((now - anchor) / periodSeconds)
  IF currentPeriod != state.lastPeriod:
    state.periodConsumed = 0       // 新周期，重置
    state.lastPeriod = currentPeriod
  newConsumed = state.periodConsumed + execution.amount
  IF newConsumed > constraint.maxAmountPerPeriod → REJECT("周期金额超限")
  ELSE → PASS, 更新 state.periodConsumed = newConsumed
```

#### 3.1.5 ExecutionWindowConstraint — 执行时间窗口

```typescript
/**
 * 约束允许执行的时间范围。
 * 支持多个窗口（OR 语义）——任一窗口内即可执行。
 * 适用于 Escrow 的提交/争议时间线等场景。
 */
interface ExecutionWindowConstraint {
  windows: TimeWindow[];           // 至少一个窗口，多个窗口之间是 OR 关系
}

interface TimeWindow {
  notBefore: number;               // Unix timestamp, 最早执行时间
  notAfter: number;                // Unix timestamp, 最晚执行时间
  label?: string;                  // 可选标签, 如 "submit", "dispute"
}
```

**求值规则：**
```
evaluate(constraint, execution):
  FOR each window IN constraint.windows:
    IF execution.timestamp >= window.notBefore AND execution.timestamp <= window.notAfter:
      RETURN PASS
  RETURN REJECT("当前时间不在任何允许的执行窗口内")
```

#### 3.1.6 ExecutionCountConstraint — 执行次数上限

```typescript
/**
 * 约束授权周期内的总执行次数。
 * 与 total_budget 独立——即使预算未用完，达到次数限制也停止。
 */
interface ExecutionCountConstraint {
  maxCount: number;                // 最大执行次数
  countMode: "total" | "per_period"; // 总次数 or 每周期次数
  periodSeconds?: number;          // countMode="per_period" 时必填
}
```

**求值规则：**
```
evaluate(constraint, execution, state):
  IF constraint.countMode == "total":
    IF state.totalExecutions >= constraint.maxCount → REJECT("总执行次数超限")
    ELSE → PASS, state.totalExecutions++
  IF constraint.countMode == "per_period":
    currentPeriod = floor((now - anchor) / constraint.periodSeconds)
    IF currentPeriod != state.lastCountPeriod:
      state.periodExecutions = 0
      state.lastCountPeriod = currentPeriod
    IF state.periodExecutions >= constraint.maxCount → REJECT("周期执行次数超限")
    ELSE → PASS, state.periodExecutions++
```

#### 3.1.7 RateLimitConstraint — 速率限制

```typescript
/**
 * 约束执行频率，防止短时间内大量执行。
 * 使用滑动窗口算法。
 */
interface RateLimitConstraint {
  maxExecutions: number;           // 窗口内最大执行次数
  windowSeconds: number;           // 滑动窗口大小 (秒)
}
```

**求值规则：**
```
evaluate(constraint, execution, state):
  // 滑动窗口: 统计过去 windowSeconds 内的执行次数
  recentCount = state.executions.filter(
    e => e.timestamp > (now - constraint.windowSeconds)
  ).length
  IF recentCount >= constraint.maxExecutions → REJECT("执行频率超限")
  ELSE → PASS, state.executions.push({ timestamp: now })
```

#### 3.1.8 AllowedPayeesConstraint — 收款方白名单

```typescript
/**
 * 约束允许的收款方地址。
 * 适用于 Agent 场景——Owner 限制 Agent 只能向特定供应商付款。
 */
interface AllowedPayeesConstraint {
  addresses: string[];             // 允许的收款方地址列表
  mode: "whitelist" | "blacklist"; // 白名单 or 黑名单
}
```

**求值规则：**
```
evaluate(constraint, execution):
  IF constraint.mode == "whitelist":
    IF execution.payee NOT IN constraint.addresses → REJECT("收款方不在白名单内")
  IF constraint.mode == "blacklist":
    IF execution.payee IN constraint.addresses → REJECT("收款方在黑名单内")
  ELSE → PASS
```

#### 3.1.9 CustomConstraint — 自定义约束

```typescript
/**
 * 可扩展的自定义约束。
 * 通过命名空间隔离，支持协议演进和第三方扩展。
 * Facilitator 可注册 custom constraint 的求值器。
 */
interface CustomConstraint {
  namespace: string;               // 命名空间, 如 "okx.metered.v1"
  evaluator?: string;              // 可选外部求值合约/服务地址
  params: Record<string, unknown>; // 自定义参数
}
```

**求值规则：**
```
evaluate(constraint, execution, state):
  handler = registry.getHandler(constraint.namespace)
  IF handler == null → REJECT("未知的自定义约束: " + constraint.namespace)
  RETURN handler.evaluate(constraint.params, execution, state)
```

#### 3.1.10 Constraint 组合语义

```typescript
/**
 * 多个 Constraint 之间的组合关系:
 * - 默认是 AND 语义 — 所有 Constraint 都必须通过
 * - 同类型 Constraint 不允许重复 (除 execution_window 和 custom)
 * - execution_window 的多个 TimeWindow 内部是 OR 语义
 */

// 求值引擎
function evaluateConstraints(
  constraints: Constraint[],
  execution: PayExecution,
  state: AuthorizationState
): EvaluationResult {
  const results: ConstraintResult[] = [];

  for (const constraint of constraints) {
    const result = evaluateSingle(constraint, execution, state);
    results.push(result);

    if (result.status === "rejected") {
      // AND 语义: 任一失败则整体失败
      return {
        status: "rejected",
        failedConstraint: constraint.kind,
        reason: result.reason,
        details: results
      };
    }
  }

  return { status: "approved", details: results };
}

interface EvaluationResult {
  status: "approved" | "rejected";
  failedConstraint?: string;
  reason?: string;
  details: ConstraintResult[];
}

interface ConstraintResult {
  kind: string;
  status: "passed" | "rejected";
  reason?: string;
  consumed?: string;               // 本次消耗量 (如有)
  remaining?: string;              // 剩余额度 (如有)
}
```

---

### 3.2 PaymentIntent 预设（语义层）

PaymentIntent 是面向传统开发者的高级入口。每个 Intent 是预定义的业务模板，有确定性的 Constraint 展开规则。

#### 3.2.1 PaymentIntent Tagged Union

```typescript
/**
 * PaymentIntent 是预定义的业务支付模板。
 * 每个 Intent 等价于一组特定的 Constraint 组合。
 * Intent 只是语义糖——Facilitator 内部统一转换为 Constraint 求值。
 */
type PaymentIntent =
  | { kind: "exact";        exact: ExactIntent }
  | { kind: "subscription"; subscription: SubscriptionIntent }
  | { kind: "channel";      channel: ChannelIntent }
  | { kind: "metered";      metered: MeteredIntent }
  | { kind: "escrow";       escrow: EscrowIntent };
```

#### 3.2.2 ExactIntent — 一次性精确扣款

```typescript
/**
 * 最简单的支付场景：精确金额的一次性扣款。
 * 等价于: scope=single + [amount_max(maxAmount=amount)]
 */
interface ExactIntent {
  amount: string;                  // 精确扣款金额, atomic units
  memo?: string;                   // 可选链上 memo (bytes32 hex)
}
```

**Constraint 展开规则：**
```typescript
// ExactIntent → Constraint[] 展开
function expandExactIntent(intent: ExactIntent): {
  scope: "single";
  constraints: Constraint[];
} {
  return {
    scope: "single",
    constraints: [
      {
        kind: "amount_max",
        amount_max: {
          maxAmount: intent.amount,
          minAmount: intent.amount    // 精确扣款: min = max = amount
        }
      }
    ]
  };
}

// 展开示例:
// ExactIntent { amount: "1000000" }
// → scope: "single"
// → constraints: [
//     { kind: "amount_max", amount_max: { maxAmount: "1000000", minAmount: "1000000" } }
//   ]
```

#### 3.2.3 SubscriptionIntent — 周期订阅

```typescript
/**
 * 周期性扣款场景：每期固定/浮动金额。
 * 等价于: scope=bounded + [amount_per_period, execution_count, execution_window]
 */
interface SubscriptionIntent {
  amountPerPeriod: string;         // 每期金额, atomic units
  amountMode: "fixed" | "metered"; // 固定金额 or 浮动计量
  periodSeconds: number;           // 周期长度 (秒), 如 2592000 = 30天
  maxPeriods: number;              // 最大期数, 0 = 无限
  startAt: number;                 // 开始时间 (Unix timestamp), 0 = 立即
  contract: string;                // 订阅合约地址

  // amountMode="metered" 时的子模式
  metered?: {
    unit: string;                  // 计量单位
    invoiceTTL?: number;           // 发票有效期 (秒)
  };

  plan?: {
    name: string;                  // 套餐名称
  };
}
```

**Constraint 展开规则：**
```typescript
// SubscriptionIntent → Constraint[] 展开
function expandSubscriptionIntent(intent: SubscriptionIntent): {
  scope: "bounded";
  constraints: Constraint[];
} {
  const constraints: Constraint[] = [
    // 约束 1: 每周期金额上限
    {
      kind: "amount_per_period",
      amount_per_period: {
        maxAmountPerPeriod: intent.amountPerPeriod,
        periodSeconds: intent.periodSeconds,
        periodAnchor: intent.startAt > 0 ? intent.startAt : undefined
      }
    },
    // 约束 2: 每周期只能执行一次 (固定模式) 或不限次数 (浮动模式)
    {
      kind: "execution_count",
      execution_count: {
        maxCount: intent.amountMode === "fixed" ? 1 : 100,
        countMode: "per_period",
        periodSeconds: intent.periodSeconds
      }
    }
  ];

  // 约束 3: 如果有最大期数, 增加时间窗口
  if (intent.maxPeriods > 0) {
    const startTime = intent.startAt > 0 ? intent.startAt : Math.floor(Date.now() / 1000);
    const endTime = startTime + intent.periodSeconds * intent.maxPeriods;
    constraints.push({
      kind: "execution_window",
      execution_window: {
        windows: [{
          notBefore: startTime,
          notAfter: endTime,
          label: "subscription-lifetime"
        }]
      }
    });
  }

  // 约束 4: 如果有最大期数, 增加总预算上限
  if (intent.maxPeriods > 0) {
    constraints.push({
      kind: "total_budget",
      total_budget: {
        totalAmount: (BigInt(intent.amountPerPeriod) * BigInt(intent.maxPeriods)).toString()
      }
    });
  }

  return { scope: "bounded", constraints };
}

// 展开示例:
// SubscriptionIntent { amountPerPeriod: "9990000", periodSeconds: 2592000, maxPeriods: 12, startAt: 1715500000 }
// → scope: "bounded"
// → constraints: [
//     { kind: "amount_per_period", amount_per_period: { maxAmountPerPeriod: "9990000", periodSeconds: 2592000, periodAnchor: 1715500000 } },
//     { kind: "execution_count", execution_count: { maxCount: 1, countMode: "per_period", periodSeconds: 2592000 } },
//     { kind: "execution_window", execution_window: { windows: [{ notBefore: 1715500000, notAfter: 1746604000, label: "subscription-lifetime" }] } },
//     { kind: "total_budget", total_budget: { totalAmount: "119880000" } }
//   ]
```

#### 3.2.4 ChannelIntent — 支付通道

```typescript
/**
 * 高频微支付场景：预充押金，通道内递增 voucher。
 * 等价于: scope=bounded + [total_budget, allowed_payees, execution_window, rate_limit?]
 */
interface ChannelIntent {
  contract: string;                // 通道合约地址
  reuseChannelId?: string

... [OUTPUT TRUNCATED - 59 chars omitted out of 50059 total] ...

total] ...

  }
  },
  "constraints": [
    {
      "kind": "amount_per_period",
      "amount_per_period": {
        "maxAmountPerPeriod": "9990000",
        "periodSeconds": 2592000,
        "periodAnchor": 1747100000
      }
    },
    {
      "kind": "execution_count",
      "execution_count": { "maxCount": 1, "countMode": "per_period", "periodSeconds": 2592000 }
    },
    {
      "kind": "execution_window",
      "execution_window": {
        "windows": [{ "notBefore": 1747100000, "notAfter": 1778204000 }]
      }
    },
    {
      "kind": "total_budget",
      "total_budget": { "totalAmount": "119880000" }
    },
    {
      "kind": "rate_limit",
      "rate_limit": { "maxExecutions": 1, "windowSeconds": 86400 }
    },
    {
      "kind": "allowed_payees",
      "allowed_payees": {
        "addresses": ["0xSaaSProvider"],
        "mode": "whitelist"
      }
    }
  ]
}
```

**说明：** `intent` 仅作语义标注（告诉 UI 和审计系统"这是一个订阅"），实际约束以 `constraints` 为准。`constraints` 在订阅的基础上额外增加了 `rate_limit`（每天最多执行一次）和 `allowed_payees`（限定供应商）。

---

## 6. HTTP 传输层

### 6.1 统一传输规范

Hybrid 协议的 HTTP 传输层兼容两种入口模式，使用统一的 header 和 endpoint 规范。

#### 6.1.1 Endpoint 定义

| Method | Path | 描述 | 请求体 |
|---|---|---|---|
| `GET` | `/{resource}` | 访问受保护资源 | — |
| `POST` | `/pay/offer` | 创建报价 (Seller → Facilitator) | `PaymentOffer` |
| `POST` | `/pay/authorize` | 提交授权 (Buyer → Facilitator) | `PayAuthorization` |
| `POST` | `/pay/execute` | 触发执行 (Seller → Facilitator, seller_driven 模式) | `ExecutionRequest` |
| `GET` | `/pay/receipt/{executionId}` | 查询执行凭证 | — |
| `GET` | `/pay/status/{authorizationId}` | 查询授权状态和消耗 | — |
| `POST` | `/pay/refund` | 发起退款 (Seller → Facilitator) | `RefundAuthorization` |

#### 6.1.2 402 响应格式

当 Buyer 访问受保护资源但未付款时，Seller 返回 `402 Payment Required`：

```http
HTTP/1.1 402 Payment Required
Content-Type: application/json
X-Payment-Protocol: app-hybrid/1
X-Payment-Mode: intent+constraint

{
  "protocol": "app-hybrid/1",
  "offer": { ... },
  "acceptedCredentials": ["eip3009", "permit2"],
  "facilitatorEndpoint": "https://web3.okx.com/api/v6/pay/app"
}
```

#### 6.1.3 支付请求 Header

Buyer 携带支付凭证重新请求资源：

```http
GET /v1/report/2026-q1 HTTP/1.1
Host: api.example.com
X-Payment-Protocol: app-hybrid/1
X-Payment-Authorization: <base64(PayAuthorization JSON)>
X-Payment-Mode: intent
```

或 Constraint 模式：

```http
GET /v1/report/2026-q1 HTTP/1.1
Host: api.example.com
X-Payment-Protocol: app-hybrid/1
X-Payment-Authorization: <base64(PayAuthorization JSON)>
X-Payment-Mode: constraint
```

#### 6.1.4 支付完成后响应 Header

```http
HTTP/1.1 200 OK
Content-Type: application/json
X-Payment-Receipt: <base64(PayReceipt JSON)>
X-Payment-Consumed: {"totalBudget":{"consumed":"5000000","remaining":"45000000"}}
X-Payment-Access-Token: <JWT or opaque token>
```

#### 6.1.5 持续访问 Header

后续请求携带 AccessProof：

```http
GET /v1/data/stream HTTP/1.1
Host: api.example.com
X-Payment-Access: <base64(AccessProof JSON)>
```

### 6.2 Header 总表

| Header | 方向 | 描述 | 出现场景 |
|---|---|---|---|
| `X-Payment-Protocol` | 双向 | 协议标识 `app-hybrid/1` | 所有支付相关请求/响应 |
| `X-Payment-Mode` | Buyer→Seller | 入口模式 `intent` / `constraint` / `hybrid` | 首次支付请求 |
| `X-Payment-Authorization` | Buyer→Seller | Base64 编码的 PayAuthorization | 首次支付请求 |
| `X-Payment-Receipt` | Seller→Buyer | Base64 编码的 PayReceipt | 支付完成响应 |
| `X-Payment-Consumed` | Seller→Buyer | 约束消耗摘要 JSON | 每次执行后的响应 |
| `X-Payment-Access-Token` | Seller→Buyer | 访问令牌 | mode=persistent 的首次响应 |
| `X-Payment-Access` | Buyer→Seller | Base64 编码的 AccessProof | 持续访问请求 |
| `X-Payment-Receipt-Ref` | Buyer→Seller | Receipt ID 引用 | 简化的持续访问请求 |
| `X-Payment-Offer` | Seller→Buyer | Base64 编码的 PaymentOffer | 402 响应 |

### 6.3 错误码

| HTTP Status | 错误码 | 描述 |
|---|---|---|
| `400` | `INVALID_AUTHORIZATION` | PayAuthorization 格式错误或字段缺失 |
| `400` | `OFFER_INCOMPLETE` | Offer 既无 intent 也无 constraints |
| `400` | `SCOPE_MISMATCH` | scope 与 intent 要求不一致 |
| `401` | `SIGNATURE_INVALID` | 签名验证失败 |
| `402` | `PAYMENT_REQUIRED` | 未付款 |
| `403` | `CONSTRAINT_VIOLATION` | Constraint 求值失败 |
| `403` | `AUTHORIZATION_EXPIRED` | 授权已过期 |
| `403` | `BUDGET_EXHAUSTED` | 总预算已耗尽 |
| `403` | `PERIOD_BUDGET_EXHAUSTED` | 周期预算已耗尽 |
| `403` | `EXECUTION_COUNT_EXCEEDED` | 执行次数超限 |
| `403` | `RATE_LIMIT_EXCEEDED` | 执行频率超限 |
| `403` | `PAYEE_NOT_ALLOWED` | 收款方不在白名单内 |
| `403` | `WINDOW_CLOSED` | 不在允许的执行时间窗口内 |
| `404` | `AUTHORIZATION_NOT_FOUND` | 授权 ID 不存在 |
| `409` | `SINGLE_SCOPE_EXHAUSTED` | single 授权已执行过 |
| `500` | `EXECUTION_FAILED` | 链上执行失败 |
| `500` | `UNKNOWN_CONSTRAINT` | 遇到未注册的 custom constraint |

---

## 7. 与 x402 / MPP / AP2 / 纯Intent / 纯Constraint 的对比

### 7.1 全维度对比矩阵

| 维度 | x402 | MPP | AP2 | 纯 Intent 模型 | 纯 Constraint 模型 | **Hybrid 模型** |
|---|---|---|---|---|---|---|
| **核心范式** | Intent-based | Challenge-Response | Constraint-based | Intent-only | Constraint-only | **Intent + Constraint 双层** |
| **业务模板** | scheme 机制 | 无内置 | 无 | 5 种 PaymentIntent | 无 | **5 种 Intent + 8 种 Constraint** |
| **可组合性** | 低 (scheme 固定) | 低 | 高 (约束自由组合) | 低 (Intent 预定义) | 高 | **高 (Constraint 底层可组合)** |
| **Agent 表达力** | 弱 | 弱 | 强 | 弱 | 强 | **强 (Constraint 入口)** |
| **传统开发者友好度** | 高 | 中 | 低 | 高 | 低 | **高 (Intent 入口)** |
| **新场景扩展** | 需注册新 scheme | 需改协议 | 组合已有 constraint | 需添加新 Intent | 组合已有 constraint | **先用 Constraint, 成熟后提升为 Intent** |
| **支付场景覆盖** | exact, subscription | exact | 理论无限 | 5 种预设 | 理论无限 | **5 种预设 + 无限组合** |
| **传输层** | HTTP 402 原生 | HTTP 原生 | HTTP 适配 | HTTP 402 | HTTP 适配 | **HTTP 402 统一** |
| **签名方式** | 与 scheme 绑定 | 与 challenge 绑定 | 与 constraint 解耦 | 与 intent 解耦 | 与 constraint 解耦 | **完全解耦** |
| **协议复杂度** | 低 | 中 | 中 | 低 | 中 | **中偏高 (双入口)** |
| **文档/SDK 维护** | 少 | 少 | 中 | 少 | 中 | **较多 (两套入口文档)** |
| **互操作性 (x402)** | — | 中 | 低 | 高 (同范式) | 低 | **高 (Intent 路径直接兼容)** |
| **互操作性 (AP2)** | 低 | 低 | — | 低 | 高 (同范式) | **高 (Constraint 路径直接兼容)** |

### 7.2 与 x402 的互操作

```
x402 PaymentRequirements (scheme=exact)
  ↓ translator
Hybrid PaymentOffer { intent: { kind: "exact", ... } }
  ↓ 正常流程
Hybrid PayAuthorization { intent: { kind: "exact", ... } }
  ↓ translator
x402 X-PAYMENT header
```

**具体映射：**

| x402 字段 | Hybrid 字段 |
|---|---|
| `scheme` | `intent.kind` |
| `maxAmountRequired` | `intent.exact.amount` |
| `asset` | `asset.contract` |
| `network` | `network.caip2` |
| `payTo` | `payee.address` |
| `facilAddress` | `facilitator.address` |

Intent 路径与 x402 天然兼容，可以实现零损失的双向转换。

### 7.3 与 AP2 的互操作

```
AP2 Authorization { constraints: [...] }
  ↓ translator
Hybrid PayAuthorization { constraints: [...] }
  ↓ 正常流程
Hybrid PayReceipt
  ↓ translator
AP2 Receipt
```

**具体映射：**

| AP2 Constraint | Hybrid Constraint |
|---|---|
| `amount_cap` | `amount_max` |
| `budget` | `total_budget` |
| `period_budget` | `amount_per_period` |
| `time_window` | `execution_window` |
| `exec_count` | `execution_count` |
| `payee_whitelist` | `allowed_payees` |

Constraint 路径与 AP2 天然兼容，可以实现低摩擦的双向转换。

### 7.4 关键优势分析

**对比纯 Intent 模型的优势：**
- Agent 自主消费场景无法用 Intent 表达，Hybrid 通过 Constraint 入口覆盖
- 新场景不需要等 Intent 定义，先用 Constraint 组合快速验证
- 精细化约束控制（如 rate_limit + allowed_payees 组合）Intent 无法表达

**对比纯 Constraint 模型的优势：**
- 传统开发者不需要理解 Constraint 组合，直接用 Intent 模板
- UI/钱包可以根据 Intent 类型显示友好的业务语义
- 审计追踪有明确的业务标签（"这是一笔订阅" vs "这是 4 个约束"）

**对比两者都有的优势：**
- 与 x402 和 AP2 都有清晰的互操作路径
- 协议演进路径清晰：Constraint → 实践验证 → 提升为 Intent
- 开发者可以根据场景自由选择入口，无需二选一

---

## 8. 安全模型

### 8.1 威胁模型

| 威胁 | 严重度 | 攻击向量 | 缓解措施 |
|---|---|---|---|
| **Intent 展开错误** | 🔴 严重 | Facilitator 实现错误导致 Intent 展开为更宽松的 Constraint | 确定性展开规则 + 展开结果校验 + 客户端可独立验证 |
| **Constraint 绕过** | 🔴 严重 | 恶意 Facilitator 跳过 Constraint 求值 | Payer 签名绑定 constraints hash；链上合约可选验证 |
| **双入口冲突** | 🟡 中等 | intent 和 constraints 语义矛盾 | constraints 优先原则；Facilitator 可选检查一致性 |
| **签名重放** | 🔴 严重 | 旧签名被重新提交 | nonce/authorizationId 唯一；validBefore 时间限制 |
| **Offer 篡改** | 🔴 严重 | 中间人修改 Offer 内容 | offerHash 绑定；Buyer 签名覆盖 offerHash |
| **预算耗尽攻击** | 🟡 中等 | 快速大量小额执行耗尽预算 | rate_limit 约束 + amount_max 下限 |
| **未知 Constraint 类型** | 🟡 中等 | 新版 Constraint 被旧版 Facilitator 忽略 | fail-closed：未知 Constraint 一律拒绝 |
| **未知 Intent 类型** | 🟡 中等 | 新版 Intent 被旧版 Facilitator 忽略 | fail-closed：未知 Intent 一律拒绝 |

### 8.2 Intent 展开正确性保障

Intent 展开是混合模型最关键的安全环节。如果展开错误，可能导致 Payer 的授权范围被意外扩大。

#### 8.2.1 确定性展开

```typescript
/**
 * 展开规则必须是确定性的 (deterministic):
 * - 同一 Intent 输入永远产生同一 Constraint[] 输出
 * - 不依赖外部状态 (时间除外, 且时间只用于 notBefore/notAfter)
 * - 不依赖随机数
 *
 * 验证: 客户端和 Facilitator 独立展开, 结果必须一致
 */
function verifyExpansion(intent: PaymentIntent): boolean {
  const clientExpanded = expandIntent(intent);     // 客户端展开
  const facilitatorExpanded = expandIntent(intent); // Facilitator 展开
  return deepEqual(clientExpanded, facilitatorExpanded);
}
```

#### 8.2.2 展开结果 Hash 绑定

```typescript
/**
 * PayAuthorization 可选包含展开结果的 hash,
 * 用于客户端独立验证 Facilitator 的展开是否正确。
 */
interface PayAuthorization {
  // ... 其他字段 ...

  // 可选: 客户端独立计算的展开结果 hash
  expandedConstraintsHash?: string;  // keccak256(canonicalize(expandedConstraints))
}

// Facilitator 验证:
function validateExpansionHash(auth: PayAuthorization): void {
  if (auth.intent && auth.expandedConstraintsHash) {
    const expanded = expandIntent(auth.intent);
    const hash = keccak256(canonicalize(expanded.constraints));
    if (hash !== auth.expandedConstraintsHash) {
      throw new SecurityError("EXPANSION_MISMATCH",
        "客户端展开结果与 Facilitator 展开结果不一致, 可能存在实现版本差异");
    }
  }
}
```

### 8.3 Constraint 优先原则的安全意义

当 `intent` 和 `constraints` 同时提供时，`constraints` 优先。这不仅仅是设计选择，而是安全原则：

```
场景: Buyer 提交 {
  intent: subscription { amountPerPeriod: "10000000" },
  constraints: [
    { kind: "amount_per_period", amount_per_period: { maxAmountPerPeriod: "5000000", ... } }
  ]
}

如果 intent 优先: Facilitator 按 $10/期执行 — Buyer 可能被多扣
如果 constraints 优先: Facilitator 按 $5/期执行 — Buyer 的显式约束被尊重 ✅
```

**原则：Payer 的显式约束永远比推导出的约束更安全。**

### 8.4 Fail-Closed 策略

```typescript
/**
 * 未知类型的处理策略: fail-closed
 * - 未知的 Constraint kind → 拒绝整个授权
 * - 未知的 Intent kind → 拒绝整个授权
 * - 未知的 credential kind → 拒绝整个授权
 *
 * 理由: 忽略未知约束可能导致安全漏洞
 */

function validateConstraintKinds(constraints: Constraint[]): void {
  const knownKinds = new Set([
    "amount_max", "total_budget", "amount_per_period",
    "execution_window", "execution_count", "rate_limit",
    "allowed_payees", "custom"
  ]);

  for (const constraint of constraints) {
    if (!knownKinds.has(constraint.kind)) {
      throw new SecurityError("UNKNOWN_CONSTRAINT",
        `未知的 Constraint 类型: ${constraint.kind}。出于安全考虑, 拒绝处理。`);
    }
  }
}

function validateIntentKind(intent: PaymentIntent): void {
  const knownKinds = new Set([
    "exact", "subscription", "channel", "metered", "escrow"
  ]);

  if (!knownKinds.has(intent.kind)) {
    throw new SecurityError("UNKNOWN_INTENT",
      `未知的 Intent 类型: ${intent.kind}。出于安全考虑, 拒绝处理。`);
  }
}
```

### 8.5 签名覆盖范围

```typescript
/**
 * Payer 签名必须覆盖以下字段 (防篡改):
 */
interface SignedPayload {
  // 核心字段 — 必须覆盖
  authorizationId: string;
  offerRef: OfferRef;              // 含 offerHash
  scope: "single" | "bounded";
  intent?: PaymentIntent;          // 如有
  constraints?: Constraint[];      // 如有
  network: ChainRef;
  asset: AssetRef;
  payer: PartyRef;
  payee: PartyRef;
  validBefore: number;

  // 可选 — 建议覆盖
  expandedConstraintsHash?: string; // Intent 展开结果 hash
}

// 签名计算:
// signedHash = keccak256(canonicalize(SignedPayload))
// signature = sign(signedHash, payerPrivateKey)
```

### 8.6 Custom Constraint 安全

```typescript
/**
 * custom Constraint 的安全限制:
 * 1. namespace 必须是已注册的 (Phase 2 强制)
 * 2. evaluator 如果指向外部服务, 必须在 Facilitator 的白名单内
 * 3. params 大小限制: JSON 序列化 ≤ 4096 bytes
 * 4. evaluator 超时: 最多 5 秒, 超时视为 REJECT
 */

const CUSTOM_CONSTRAINT_LIMITS = {
  maxParamsSize: 4096,             // bytes
  evaluatorTimeoutMs: 5000,        // 毫秒
  maxCustomPerAuth: 3,             // 每个授权最多 3 个 custom constraint
};
```

### 8.7 审计日志要求

```typescript
/**
 * 所有 PayAuthorization 处理必须记录审计日志:
 */
interface AuditEntry {
  timestamp: number;
  authorizationId: string;
  action: "received" | "expanded" | "evaluated" | "executed" | "rejected";

  // Intent 展开审计 (如果是 Intent 入口)
  intentExpansion?: {
    inputIntent: string;           // Intent kind
    outputConstraints: string[];   // 展开后的 Constraint kinds
    clientHash?: string;           // 客户端提供的 hash
    serverHash: string;            // 服务端计算的 hash
    match: boolean;                // 是否一致
  };

  // Constraint 求值审计
  constraintEvaluation?: {
    results: Array<{
      kind: string;
      status: "passed" | "rejected";
      reason?: string;
    }>;
  };

  // 执行结果
  executionResult?: {
    txHash?: string;
    status: string;
    amount?: string;
  };
}
```

---

## 9. 优势与局限

### 9.1 优势

#### 9.1.1 兼顾传统开发者和 Agent 场景

```
传统开发者:
  "我要做月付 $9.99 订阅"
  → PayAuthorization { intent: { kind: "subscription", ... } }
  → 5 分钟集成完成

Agent 框架开发者:
  "Agent 有 $50 预算, 限 3 个供应商, 每次最多 $5"
  → PayAuthorization { constraints: [...] }
  → 完全自定义控制
```

这不是"两个协议粘在一起"，而是**同一协议的两个抽象层**。底层是统一的 Constraint 求值引擎，Intent 只是预设的语义糖。

#### 9.1.2 与 x402 和 AP2 都有互操作路径

| 互操作方向 | 通过路径 | 转换成本 |
|---|---|---|
| x402 → Hybrid | Intent 路径 | 近乎零成本 (scheme → intent.kind) |
| Hybrid → x402 | Intent 路径 | 近乎零成本 (intent.kind → scheme) |
| AP2 → Hybrid | Constraint 路径 | 低成本 (字段名映射) |
| Hybrid → AP2 | Constraint 路径 | 低成本 (字段名映射) |

#### 9.1.3 协议演进路径清晰

```
新业务场景出现
  ↓
先用 Constraint 组合表达 (无需改协议)
  ↓
社区实践, 验证场景成熟度
  ↓
提炼为新的 Intent 类型 (协议小版本升级)
  ↓
SDK 添加新 Intent 支持
  ↓
传统开发者获得新模板
```

例如未来可能的新 Intent：
- `intent: "recurring_budget"` — 周期性预算（非订阅，无固定收款方）
- `intent: "auction"` — 拍卖竞价
- `intent: "streaming"` — 实时流式支付

这些都可以先用 Constraint 组合验证，成熟后再提升。

#### 9.1.4 底层统一, 复杂度不重复

虽然有两个入口，但 Facilitator 只需实现一套 Constraint 求值引擎。Intent 展开器是一层薄薄的转换逻辑（约 200 行代码），不引入新的执行路径。

```
Intent 入口 ──expand()──┐
                        │
                        ▼
                 Constraint[] ──evaluate()──▶ 执行
                        ▲
                        │
Constraint 入口 ────────┘
```

### 9.2 局限

#### 9.2.1 两套入口增加心智负担

开发者需要理解"什么时候用 Intent，什么时候用 Constraint"。虽然有决策树（§4.5），但新手仍可能困惑。

**缓解：** SDK 默认提供 Intent 入口，Constraint 入口作为"高级模式"暴露。文档以 Intent 为主线，Constraint 作为补充章节。

#### 9.2.2 Intent ↔ Constraint 映射可能有歧义

反向推断（Constraint → Intent）不是一对一映射。例如 `[amount_max]` 可能是 metered 也可能是 exact（当 minAmount 未设置时）。

**缓解：** 反向推断仅用于 UI 提示和审计，不影响协议执行。当无法确定时，显示"自定义约束组合"。

#### 9.2.3 文档/SDK 需维护两套说明

每个场景需要同时提供 Intent 示例和 Constraint 示例，文档量约为单模型的 1.5 倍。

**缓解：** 代码生成工具可以从 Intent 定义自动生成 Constraint 展开文档。SDK 的 Intent 方法内部调用 Constraint 方法，减少代码重复。

#### 9.2.4 展开规则的版本管理

Intent 展开规则可能随协议版本变化。不同版本的 Facilitator 可能展开结果不同。

**缓解：** 展开规则绑定协议版本 `app-hybrid/1`；跨版本时必须同步升级展开器；`expandedConstraintsHash` 可用于检测版本不一致。

---

## 10. 附录

### 10.1 完整 TypeScript 类型定义汇总

```typescript
// ============================================================
// App Payment Protocol - Hybrid Model
// 完整类型定义 v0.1
// ============================================================

// === 基础类型 ===

interface ChainRef {
  caip2: string;
}

interface AssetRef {
  contract: string;
  symbol?: string;
  decimals?: number;
}

interface PartyRef {
  address: string;
  name?: string;
}

interface FacilitatorRef {
  address: string;
  endpoint: string;
  feeBps?: number;
}

interface ResourceDesc {
  uri: string;
  description?: string;
  mimeType?: string;
}

interface AccessSpec {
  proof: "siwx" | "subscription-id" | "channel-id" | "receipt-ref";
  scope: { type: "uri" | "uri-prefix" | "tool" | "all"; value: string };
  ttlSeconds?: number;
  sla?: { rateLimit?: string; qps?: number };
}

interface SigningHint {
  credential: CredentialKind;
  domain: EIP712Domain;
  validity: { maxAfterOfferSeconds?: number; maxBeforeOfferSeconds: number };
  cosigners?: PartyRef[];
}

type CredentialKind = "eip3009" | "permit2" | "permit2-batch" | "channel-voucher" | "siwx";

interface EIP712Domain {
  name: string;
  version: string;
  chainId: number;
  verifyingContract?: string;
}

interface TimeWindow {
  notBefore: number;
  notAfter: number;
  label?: string;
}

// === Constraint 原语 ===

type Constraint =
  | { kind: "amount_max";          amount_max: AmountMaxConstraint }
  | { kind: "total_budget";        total_budget: TotalBudgetConstraint }
  | { kind: "amount_per_period";   amount_per_period: AmountPerPeriodConstraint }
  | { kind: "execution_window";    execution_window: ExecutionWindowConstraint }
  | { kind: "execution_count";     execution_count: ExecutionCountConstraint }
  | { kind: "rate_limit";          rate_limit: RateLimitConstraint }
  | { kind: "allowed_payees";      allowed_payees: AllowedPayeesConstraint }
  | { kind: "custom";              custom: CustomConstraint };

interface AmountMaxConstraint {
  maxAmount: string;
  minAmount?: string;
}

interface TotalBudgetConstraint {
  totalAmount: string;
  consumed?: string;
}

interface AmountPerPeriodConstraint {
  maxAmountPerPeriod: string;
  periodSeconds: number;
  periodAnchor?: number;
}

interface ExecutionWindowConstraint {
  windows: TimeWindow[];
}

interface ExecutionCountConstraint {
  maxCount: number;
  countMode: "total" | "per_period";
  periodSeconds?: number;
}

interface RateLimitConstraint {
  maxExecutions: number;
  windowSeconds: number;
}

interface AllowedPayeesConstraint {
  addresses: string[];
  mode: "whitelist" | "blacklist";
}

interface CustomConstraint {
  namespace: string;
  evaluator?: string;
  params: Record<string, unknown>;
}

// === PaymentIntent 预设 ===

type PaymentIntent =
  | { kind: "exact";        exact: ExactIntent }
  | { kind: "subscription"; subscription: SubscriptionIntent }
  | { kind: "channel";      channel: ChannelIntent }
  | { kind: "metered";      metered: MeteredIntent }
  | { kind: "escrow";       escrow: EscrowIntent };

interface ExactIntent {
  amount: string;
  memo?: string;
}

interface SubscriptionIntent {
  amountPerPeriod: string;
  amountMode: "fixed" | "metered";
  periodSeconds: number;
  maxPeriods: number;
  startAt: number;
  contract: string;
  metered?: {
    unit: string;
    invoiceTTL?: number;
  };
  plan?: { name: string };
}

interface ChannelIntent {
  contract: string;
  reuseChannelId?: string;
  deposit: string;
  minVoucherDelta: string;
  meter?: {
    unit: "llm_token" | "api_call" | "byte" | "second" | "request" | "custom";
    unitPrice: string;
    customUnit?: string;
  };
  lifetime: { maxDurationSeconds?: number; autoCloseAt?: number };
}

interface MeteredIntent {
  ceiling: string;                 // 单次请求金额上限, atomic units
  meter: {
    unit: "llm_token" | "api_call" | "byte" | "second" | "request" | "custom";
    unitPrice: string;
    customUnit?: string;
  };
}

interface EscrowIntent {
  amount: string;
  contract: string;
  evaluator: PartyRef;
  timeline: {
    deadlineTimestamp: number;       // 交付截止时间 (Unix timestamp)
    disputeWindowSec: number;        // 争议窗口长度 (秒)
  };
  externalRef?: { system: string; id: string };
  hook?: { contract: string; data: string };
  salt: string;
}

// === PaymentOffer ===

interface PaymentOffer {
  protocol: "app-hybrid/1";
  offerId: string;
  network: ChainRef;
  asset: AssetRef;
  payee: PartyRef;
  intent?: PaymentIntent;
  constraints?: Constraint[];
  suggestedScope: "single" | "bounded";
  mode: "instant" | "persistent";
  access?: AccessSpec;
  facilitator?: FacilitatorRef;
  validBefore: number;
  resource?: ResourceDesc;
  signingHint: SigningHint;
}

// === PayAuthorization ===

interface OfferRef {
  offerId: string;
  offerHash: string;
}

interface PayAuthorization {
  protocol: "app-hybrid/1";
  authorizationId: string;
  offerRef: OfferRef;
  scope: "single" | "bounded";
  intent?: PaymentIntent;
  constraints?: Constraint[];
  network: ChainRef;
  asset: AssetRef;
  payer: PartyRef;
  payee: PartyRef;
  credential: PaymentCredential;
  validBefore: number;
  createdAt: number;
  expandedConstraintsHash?: string;
}

type PaymentCredential =
  | { kind: "eip3009";       eip3009: EIP3009Credential }
  | { kind: "permit2";       permit2: Permit2Credential }
  | { kind: "permit2_batch"; permit2_batch: Permit2BatchCredential }
  | { kind: "channel_open";  channel_open: ChannelOpenCredential };

interface EIP3009Credential {
  from: string;
  to: string;
  value: string;
  validAfter: number;
  validBefore: number;
  nonce: string;
  signature: string;
}

interface Permit2Credential {
  permit: {
    details: { token: string; amount: string; expiration: number; nonce: number };
    spender: string;
    sigDeadline: number;
  };
  signature: string;
}

interface Permit2BatchCredential {
  permit: {
    details: Array<{ token: string; amount: string; expiration: number; nonce: number }>;
    spender: string;
    sigDeadline: number;
  };
  signature: string;
  totalPeriods: number;
}

interface ChannelOpenCredential {
  channelId: string;
  deposit: string;
  signature: string;
}

// === PayExecution ===

interface PayExecution {
  executionId: string;
  authorizationId: string;
  sequenceNumber: number;
  amount: string;
  payee: string;
  requestedAt: number;
  executedAt?: number;
  txHash?: string;
  blockNumber?: number;
  gasUsed?: string;
  status: "pending" | "submitted" | "confirmed" | "failed" | "rejected";
  failureReason?: string;
  metering?: {
    unit: string;
    quantity: string;
    unitPrice: string;
    breakdown?: string;
  };
}

// === PayReceipt ===

interface PayReceipt {
  protocol: "app-hybrid/1";
  receiptId: string;
  authorizationId: string;
  executionId: string;
  status: "success" | "partial" | "failed";
  amount: string;
  payee: string;
  payer: string;
  onchain: {
    txHash: string;
    blockNumber: number;
    blockTimestamp: number;
    gasUsed: string;
    logIndex?: number;
  };
  consumed: ConsumedState;
  accessToken?: AccessToken;
  issuedAt: number;
  expiresAt?: number;
  facilitatorSignature: string;
}

interface ConsumedState {
  totalBudget?: { consumed: string; remaining: string; percentage: number };
  currentPeriod?: {
    periodIndex: number;
    consumed: string;
    remaining: string;
    periodStart: number;
    periodEnd: number;
  };
  executionCount?: { total: number; remaining?: number };
  timeRemaining?: { currentWindowEnd: number; label?: string };
}

interface AccessToken {
  token: string;
  type: "siwx" | "subscription-id" | "channel-id";
  expiresAt: number;
  scope: string;
  refreshEndpoint?: string;
}

// === AccessProof (Buyer 构造) ===
// Buyer 收到 PayReceipt 后，使用其中的 accessToken.token 作为 tokenId，
// 结合自身钱包签名构造 AccessProof，用于后续向 Seller 证明访问权。

interface AccessProof {
  receiptId: string;
  authorizationId: string;
  accessTokenId: string;           // 来自 PayReceipt.accessToken.token
  proof: AccessProofBody;
  issuedAt: number;
  expiresAt: number;
  buyerSignature: string;          // Buyer 钱包签名
}

type AccessProofBody =
  | { kind: "siwx";            siwx: { message: string; signature: string; address: string } }
  | { kind: "subscription_id"; subscription_id: { subscriptionId: string; periodIndex: number } }
  | { kind: "channel_id";      channel_id: { channelId: string; latestVoucher: string } };

// === 退款 ===

interface RefundAuthorization {
  protocol: "app-hybrid/1";
  refundId: string;
  originalReceiptId: string;
  originalAuthorizationId: string;
  refundAmount: string;
  refundMode: "full" | "partial";
  reason: string;
  seller: PartyRef;
  buyer: PartyRef;
  network: ChainRef;
  asset: AssetRef;
  sellerSignature: string;
  validBefore: number;
  createdAt: number;
}

interface RefundExecution {
  executionId: string;
  refundId: string;
  amount: string;
  txHash?: string;
  status: "pending" | "submitted" | "confirmed" | "failed";
  failureReason?: string;
  executedAt?: number;
}

interface RefundReceipt {
  protocol: "app-hybrid/1";
  refundReceiptId: string;
  refundId: string;
  originalReceiptId: string;
  status: "success" | "failed";
  amount: string;
  buyer: string;
  onchain: { txHash: string; blockNumber: number; blockTimestamp: number; gasUsed: string };
  constraintAdjustment?: {
    totalBudgetRestored?: string;
    periodBudgetRestored?: string;
    executionCountRestored?: number;
  };
  issuedAt: number;
  facilitatorSignature: string;
}

// === Constraint 求值引擎 ===

interface AuthorizationState {
  authorizationId: string;
  totalConsumed: string;
  totalExecutions: number;
  periodConsumed: string;
  periodExecutions: number;
  lastPeriod: number;
  lastCountPeriod: number;
  executions: Array<{ timestamp: number; amount: string }>;
}

interface EvaluationResult {
  status: "approved" | "rejected";
  failedConstraint?: string;
  reason?: string;
  details: ConstraintResult[];
}

interface ConstraintResult {
  kind: string;
  status: "passed" | "rejected";
  reason?: string;
  consumed?: string;
  remaining?: string;
}

// === Intent 展开引擎 ===

interface IntentExpansionResult {
  scope: "single" | "bounded";
  constraints: Constraint[];
}

type IntentExpander = (intent: PaymentIntent) => IntentExpansionResult;

// === 协议错误 ===

interface ProtocolError {
  code: string;
  message: string;
  details?: Record<string, unknown>;
}
```

### 10.2 Intent ↔ Constraint 映射速查表

| # | Intent | scope | C1 | C2 | C3 | C4 | 备注 |
|---|---|---|---|---|---|---|---|
| 1 | exact | single | `amount_max(min=max=A)` | — | — | — | 最简映射 |
| 2 | subscription | bounded | `amount_per_period(APP,PS)` | `execution_count(per_period)` | `execution_window?` | `total_budget?` | C3,C4 仅 maxPeriods>0 |
| 3 | channel | bounded | `total_budget(=deposit)` | `amount_max(min=MVD,max=D)` | `execution_window` | — | — |
| 4 | metered | single | `amount_max(=ceiling)` | — | — | — | 单次请求，价格不确定 |
| 5 | escrow | single | `amount_max(min=max=A)` | `execution_window(submit+dispute)` | — | — | 2 窗口: submit + dispute |

### 10.3 版本兼容性矩阵

| 客户端版本 | Facilitator 版本 | 兼容性 | 注意事项 |
|---|---|---|---|
| hybrid/1 | hybrid/1 | ✅ 完全兼容 | — |
| hybrid/1 (intent-only) | x402-compatible | ✅ 兼容 | 通过 Intent 路径转换 |
| hybrid/1 (constraint-only) | AP2-compatible | ✅ 兼容 | 通过 Constraint 路径转换 |
| hybrid/1 | hybrid/2 (未来) | ⚠️ 需要升级 | 新 Constraint/Intent 类型可能不识别 |

### 10.4 SDK 设计建议

```typescript
// === 推荐的 SDK API 设计 ===

// 高级 API (Intent 入口, 面向传统开发者)
class PaymentClient {
  // 一次性支付
  async payExact(params: {
    amount: string;
    payee: string;
    asset: AssetRef;
  }): Promise<PayReceipt>;

  // 订阅
  async subscribe(params: {
    amountPerPeriod: string;
    periodSeconds: number;
    maxPeriods: number;
    payee: string;
  }): Promise<PayReceipt>;

  // 开通道
  async openChannel(params: {
    deposit: string;
    payee: string;
    maxDurationSeconds: number;
  }): Promise<PayReceipt>;
}

// 底层 API (Constraint 入口, 面向 Agent 开发者)
class ConstraintBuilder {
  withBudget(total: string): this;
  withAmountMax(max: string, min?: string): this;
  withPeriodBudget(amount: string, periodSeconds: number): this;
  withTimeWindow(notBefore: number, notAfter: number): this;
  withExecutionCount(max: number, mode?: "total" | "per_period"): this;
  withRateLimit(max: number, windowSeconds: number): this;
  withAllowedPayees(addresses: string[]): this;
  build(): Constraint[];
}

// 使用示例:
// Intent 入口
const receipt = await client.payExact({
  amount: "5000000",
  payee: "0xSeller",
  asset: USDC
});

// Constraint 入口
const constraints = new ConstraintBuilder()
  .withBudget("50000000")
  .withAmountMax("5000000")
  .withAllowedPayees(["0xVendorA", "0xVendorB"])
  .withRateLimit(10, 3600)
  .build();

const auth = await client.authorize({
  scope: "bounded",
  constraints,
  payee: "0x0", // 动态收款方
  asset: USDC
});
```

### 10.5 术语表

| 术语 | 英文 | 定义 |
|---|---|---|
| 意图 | Intent | 预定义的业务支付模板，是 Constraint 组合的语义糖 |
| 约束 | Constraint | 独立的授权约束原语，多个约束 AND 组合形成授权范围 |
| 展开 | Expansion | 将 Intent 转换为等价 Constraint 集合的过程 |
| 反向推断 | Reverse Inference | 从 Constraint 集合推断最可能的 Intent 类型 |
| 授权范围 | Scope | `single`(一次性) 或 `bounded`(有限期多次) |
| 求值引擎 | Evaluation Engine | Facilitator 中验证 Constraint 是否满足的组件 |
| 消耗追踪 | Consumed Tracking | 记录各约束维度的累计消耗和剩余额度 |
| 双入口 | Dual Entry | 协议同时支持 Intent 和 Constraint 两种输入方式 |
| 语义糖 | Semantic Sugar | 不增加表达力但提升易用性的高级抽象 |
| 确定性展开 | Deterministic Expansion | 同一 Intent 永远产生相同的 Constraint 集合 |

### 10.6 参考文献

| 文档 | 关系 |
|---|---|
| [x402 Protocol](https://github.com/coinbase/x402) | Intent 范式参考，互操作目标 |
| [EIP-3009: Transfer With Authorization](https://eips.ethereum.org/EIPS/eip-3009) | 签名方式之一 |
| [Permit2](https://github.com/Uniswap/permit2) | 签名方式之一 |
| [CAIP-2: Chain Agnostic Standards](https://github.com/ChainAgnostic/CAIPs/blob/main/CAIPs/caip-2.md) | 链标识 |
| [ERC-8004: Agent Registry](https://eips.ethereum.org/EIPS/eip-8004) | Agent 身份 |
| [RFC 8785: JSON Canonicalization](https://www.rfc-editor.org/rfc/rfc8785) | 哈希计算 |
| [EIP-712: Typed Structured Data Hashing](https://eips.ethereum.org/EIPS/eip-712) | 签名标准 |
| `OkPay_协议技术方案.md` | 前序版本 |
| `a2a-pay-protocol-spec-v1.md` | IM-Native 协议参考 |
| `a2a-pay-field-spec.md` | 字段规范参考 |

---

> **文档结束**
>
> 本文档定义了 App Payment Protocol 的 Hybrid Model（Intent + Constraint 混合架构）。
> 核心创新：Intent 作为高层语义糖，Constraint 作为底层原语，双层共存、统一求值。
> 状态：竞争性设计方案，待与纯 Intent 模型和纯 Constraint 模型对比评审。