# App Payment Protocol — Constraint Model (约束模型)

> 基于组合约束的 AI Agent 支付协议设计
> 协议版本: `app/1`
> 作者: OKG CIS Team
> 日期: 2026-05-12
> 状态: Draft — 三选一竞争方案之一 (Constraint-Based)

---

## 目录

- [1. 设计哲学与动机](#1-设计哲学与动机)
- [2. 协议架构](#2-协议架构)
- [3. 核心数据结构](#3-核心数据结构)
  - [3.1 Constraint — 协议核心原语](#31-constraint--协议核心原语)
  - [3.2 PaymentOffer](#32-paymentoffer)
  - [3.3 PayAuthorization](#33-payauthorization)
  - [3.4 PayExecution](#34-payexecution)
  - [3.5 PayReceipt](#35-payreceipt)
  - [3.6 AccessProof](#36-accessproof)
  - [3.7 退款结构体](#37-退款结构体-refundauthorization--refundexecution--refundreceipt)
- [4. 场景表达：用 Constraint 组合替代 Intent](#4-场景表达用-constraint-组合替代-intent)
- [5. Constraint Evaluator 规范](#5-constraint-evaluator-规范)
- [6. HTTP 传输层](#6-http-传输层)
- [7. 与 x402 / MPP / AP2 的对比](#7-与-x402--mpp--ap2-的对比)
- [8. 安全模型](#8-安全模型)
- [9. 优势与局限](#9-优势与局限)
- [10. 附录](#10-附录)

---

## 1. 设计哲学与动机

### 1.1 核心论点：授权边界 > 业务意图模板

传统支付协议（x402、MPP）的核心抽象是 **PaymentIntent（支付意图）**——将业务场景预先分类为 `exact`、`subscription`、`channel`、`metered`、`escrow` 等类型，每种类型定义专有字段。

这种设计在人类发起的、场景已知的支付中运作良好，但在 AI Agent 自主消费场景下暴露了根本缺陷：

| 问题 | Intent 模型的困境 | Constraint 模型的解法 |
|---|---|---|
| **意图爆炸** | 新场景 = 新 intent 类型 + 新字段 + 新验证逻辑 | 新场景 = 已有约束的新组合，零协议变更 |
| **跨意图重复** | `subscription` 和 `channel` 都需要 `maxAmount`、`validBefore`，但定义在不同 intent 里 | 约束天然正交、可复用 |
| **Agent 自主性缺失** | 用户必须选择一个具体 intent，Agent 无法在一个授权内灵活消费 | `scope=bounded` + 约束组合 = Agent 在边界内自主决策 |
| **协议膨胀** | 协议体积随场景数线性增长 | 协议本体固定，表达力随约束组合指数增长 |

### 1.2 灵感来源

本设计综合了以下思想：

**AP2 / Google Agentic Commerce（2025）**
- Open Mandate / Closed Mandate 二分法：Closed = 单次精确支付，Open = 受约束的多次支付
- 将授权与执行分离为独立对象
- SD-JWT 作为可选凭证格式

**OAuth 2.0 Scopes**
- 权限不是"全有或全无"，而是可组合的 scope 集合
- `read:email write:calendar` 的组合模式直接启发了约束组合

**Capability-Based Security（能力安全模型）**
- 授权是一个带有不可伪造约束的 capability token
- 持有 token + 满足约束 = 可执行操作
- 最小权限原则通过约束收窄自然实现

**UNIX 文件权限的 composability**
- `rwx` 三个正交维度的组合覆盖所有访问模式
- 本协议的 8 种约束类型是支付领域的 `rwx`

### 1.3 Intent 模型做错了什么

以 x402 V2 为例，其 PaymentIntent 定义：

```typescript
// x402 的 intent 枚举 — 每新增场景都要扩展
type PaymentIntent =
  | ExactPaymentIntent        // 一次性精确支付
  | SubscriptionPaymentIntent // 订阅（周期 + 金额 + 次数）
  | ChannelPaymentIntent      // 通道（总预算 + 逐笔扣款）
  | MeteredPaymentIntent      // 按量计费（单价 + 上限）
  | EscrowPaymentIntent;      // 担保（全额锁定，通过/失败二元判定）
```

问题 1：**`SubscriptionPaymentIntent` 和 `ChannelPaymentIntent` 共享 80% 的字段**（`maxAmount`, `validBefore`, `payee`），但在类型系统中完全独立。修改"金额上限"逻辑需要改两个地方。

问题 2：**想要"订阅 + 指定商户列表"怎么办？** 要么创建新 intent `SubscriptionWithAllowedPayeesPaymentIntent`（笛卡尔积爆炸），要么在 subscription 里塞 optional 字段（类型逐渐退化为 any）。

问题 3：**Agent 自主消费不对应任何 intent。** 用户说"帮我用最多 100 USDC 在这三个 AI 服务上消费"——这不是 subscription，不是 channel，不是 metered，不是 escrow，是一种全新的授权模式。在 intent 模型中，需要定义 `AgentAutonomousPaymentIntent`。在约束模型中，直接组合：`amount_max(10) + total_budget(100) + allowed_payees([A,B,C])`。

### 1.4 目标场景

本协议的一级目标场景：

1. **AI Agent 自主消费** — 用户授权 Agent 在约束边界内自主发起支付
2. **动态定价** — 价格在 offer 时未确定，执行时由市场决定（在约束内）
3. **用户委托多商户授权** — 一个授权覆盖多个商户的消费
4. **传统场景兼容** — 订阅、通道、担保等通过约束组合表达，无需专有 intent

---

## 2. 协议架构

### 2.1 数据流总览

```
┌─────────────────────────────────────────────────────────────────────────┐
│                        App Payment Protocol — Constraint Model          │
│                                                                         │
│  ┌──────────────┐    ┌──────────────────┐    ┌──────────────┐           │
│  │ PaymentOffer │───▶│ PayAuthorization │───▶│ PayExecution │           │
│  │ (卖方报价)   │    │ (买方授权)       │    │ (执行方扣款) │           │
│  └──────────────┘    └──────────────────┘    └──────────────┘           │
│         │                    │                       │                   │
│         │                    │                       ▼                   │
│         │                    │              ┌──────────────┐             │
│         │                    │              │  PayReceipt  │             │
│         │                    │              │ (支付收据)   │             │
│         │                    │              └──────────────┘             │
│         │                    │                       │                   │
│         │                    │                       ▼                   │
│         │                    │              ┌──────────────┐             │
│         │                    │              │ AccessProof  │             │
│         │                    │              │ (访问凭证)   │             │
│         │                    │              └──────────────┘             │
│         │                    │                                           │
│         │                    │  ┌─────────────────────────────────────┐  │
│         │                    │  │           退款通道                  │  │
│         │                    │  │                                     │  │
│         │                    │  │  RefundAuthorization                │  │
│         │                    │  │      ──▶ RefundExecution            │  │
│         │                    │  │           ──▶ RefundReceipt         │  │
│         │                    │  └─────────────────────────────────────┘  │
└─────────────────────────────────────────────────────────────────────────┘
```

### 2.2 scope 二分法：协议的关键创新

PayAuthorization 通过 `scope` 字段决定授权模式：

```
scope = 'single'                        scope = 'bounded'
┌──────────────────────┐               ┌──────────────────────────────┐
│  一次性精确支付       │               │  受约束的多次支付             │
│                      │               │                              │
│  PayAuthorization    │               │  PayAuthorization            │
│    ├─ credential ✓   │               │    ├─ constraints[] ✓        │
│    └─ (无 constraints)│               │    └─ (无 credential)        │
│          │           │               │          │                    │
│          ▼           │               │    ┌─────┼─────┐             │
│    PayExecution (1次) │               │    ▼     ▼     ▼             │
│          │           │               │  Exec1 Exec2 Exec3 ...      │
│          ▼           │               │    │     │     │             │
│    PayReceipt        │               │    ▼     ▼     ▼             │
│                      │               │  Rcpt1 Rcpt2 Rcpt3 ...      │
│  等价于 x402 exact    │               │                              │
│                      │               │  替代 subscription/channel/   │
│                      │               │  metered/escrow/agent-spend  │
└──────────────────────┘               └──────────────────────────────┘
```

**设计理念：** 不是 5 种 intent，而是 2 种 scope。`single` 是 `bounded` 的退化形式（约束为"恰好 1 次、恰好这个金额"）。这消除了 intent 枚举，所有表达力来自 `constraints[]` 的组合。

### 2.3 角色定义

```
┌──────────┐         ┌──────────────────────┐         ┌──────────┐
│  Payer   │         │  AuthorizedExecutor  │         │  Payee   │
│  (用户)  │────────▶│  (Agent / Facilitator)│────────▶│  (卖方)  │
└──────────┘ 授权    └──────────────────────┘  执行   └──────────┘
                              │
                     ConstraintEvaluator
                     (约束求值器,可在任一方)
```

| 角色 | 职责 | 身份标识 |
|---|---|---|
| **Payer（付款方/用户）** | 创建 PayAuthorization，定义约束边界 | 钱包地址 |
| **AuthorizedExecutor（授权执行方）** | 在约束边界内发起 PayExecution。通常是 AI Agent 或 Facilitator | 钱包地址 |
| **Payee（收款方/卖方）** | 发布 PaymentOffer，接收款项，返回 PayReceipt（含 accessToken ID） | 钱包地址 |
| **ConstraintEvaluator（约束求值器）** | 验证每次 PayExecution 是否满足所有约束。可运行在 Facilitator、Payee 或链上合约中 | — |

### 2.4 协议版本与兼容性

```typescript
const PROTOCOL_VERSION = 'app/1';
```

所有核心对象包含 `protocol: 'app/1'` 字段。版本演进规则：
- **补丁版本**（`app/1.1`）：新增可选字段，向后兼容
- **次要版本**（`app/1` → `app/2`）：新增约束类型（已有约束不变）
- **主版本**（`app/1` → `app-v2/1`）：不兼容变更

---

## 3. 核心数据结构

### 3.0 通用类型定义

在定义核心对象之前，先确定所有共享的基础类型：

```typescript
// ─── 协议标识 ───────────────────────────────────────────────
type ProtocolVersion = 'app/1';

// ─── 参与方引用 ─────────────────────────────────────────────
interface PartyRef {
  address: string;              // 0x 地址
  name?: string;                // 展示名(可选)
}

// ─── 资产引用 ───────────────────────────────────────────────
interface AssetRef {
  contract: string;             // 合约地址（native 资产用约定地址如 0xEEEE...）
  symbol?: string;              // 'USDC', 'ETH'（辅助展示，不用于逻辑判断）
  decimals?: number;            // 精度（辅助展示）
}

// ─── 支付凭证 ───────────────────────────────────────────────
type CredentialKind =
  | 'evm-tx'                  // EVM 链上交易（签名交易数据）
  | 'evm-permit'              // ERC-2612 Permit 签名
  | 'evm-permit2'             // Uniswap Permit2 签名
  | 'solana-tx'               // Solana 链上交易
  | 'sd-jwt'                  // SD-JWT（AP2 兼容）
  | 'lightning-invoice';      // 闪电网络发票

interface PaymentCredential {
  kind: CredentialKind;
  /** Base64 编码的签名/交易数据 */
  data: string;
}

// ─── 哈希与引用 ─────────────────────────────────────────────
/** SHA-256 hex 编码 */
type Hash256 = string;

interface OfferRef {
  offerId: string;
  offerHash: Hash256;
}

interface AuthorizationRef {
  authorizationId: string;
  authorizationHash: Hash256;
}

interface ExecutionRef {
  executionId: string;
  executionHash: Hash256;
}

// ─── 执行上下文 ─────────────────────────────────────────────
interface ExecutionContext {
  /** 订阅周期索引：第几个计费周期 */
  subscriptionPeriod?: number;
  /** 通道序列号：通道内第几笔 */
  channelSequence?: number;
  /** 计量读数：本次消费的计量值 */
  meterReading?: {
    metric: string;           // 'api_calls', 'tokens', 'gb_transferred'
    value: number;
    unit: string;
  };
}

// ─── 时间工具 ───────────────────────────────────────────────
/** Unix 时间戳（秒） */
type UnixSeconds = number;

/** ISO 8601 持续时间（'P30D', 'PT1H', 'P1M'） */
type ISODuration = string;
```

---

### 3.1 Constraint — 协议核心原语

Constraint 是本协议的灵魂。每个 Constraint 是一个带 `kind` 标签的联合类型，定义了一个**独立的、可评估的授权约束维度**。

约束之间的组合语义是 **AND（全部满足）**：一次 PayExecution 必须满足授权中的**所有**约束才能通过。

**关键安全规则：遇到未知的 `kind` 值，必须拒绝（fail-closed）。不允许 ignore-unknown 的宽松策略。**

```typescript
type Constraint =
  | AmountMaxConstraint
  | AmountPerPeriodConstraint
  | TotalBudgetConstraint
  | FrequencyConstraint
  | ExecutionCountConstraint
  | ExecutionWindowConstraint
  | AllowedPayeesConstraint
  | TimeWindowConstraint;

/** 约束类型标签 */
type ConstraintKind = Constraint['kind'];
```

以下逐一定义 8 种约束类型。

---

#### 3.1.1 AmountMaxConstraint — 单笔金额上限

**用途：** 限制每次 PayExecution 的最大金额。这是最基础的约束，几乎所有 bounded 授权都会包含。

```typescript
interface AmountMaxConstraint {
  kind: 'amount_max';
  /** 单笔金额上限（字符串表示，避免浮点精度问题） */
  maxAmount: string;
  /** 资产类型（约束绑定到特定资产） */
  asset: AssetRef;
}
```

**求值算法：**

```pseudocode
function evaluate_amount_max(constraint: AmountMaxConstraint, execution: PayExecution): boolean {
    // 1. 验证资产匹配
    if (execution.asset != constraint.asset) return REJECT("asset mismatch");
    // 2. 验证金额不超过上限
    if (to_decimal(execution.amount) > to_decimal(constraint.maxAmount)) return REJECT("amount exceeds max");
    // 3. 通过
    return ACCEPT;
}
```

**示例用例：** 用户授权 Agent 每次最多花 10 USDC 购买 API 调用。

```json
{
  "kind": "amount_max",
  "maxAmount": "10000000",
  "asset": {
    "kind": "erc20",
    "network": "eip155:1",
    "address": "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48",
    "symbol": "USDC",
    "decimals": 6
  }
}
```

---

#### 3.1.2 AmountPerPeriodConstraint — 周期金额上限

**用途：** 在滑动或固定时间窗口内限制累计消费金额。这是订阅场景的核心约束。

```typescript
interface AmountPerPeriodConstraint {
  kind: 'amount_per_period';
  /** 周期内累计金额上限 */
  maxAmountPerPeriod: string;
  /** 周期长度 (ISO 8601 duration) */
  period: ISODuration;
  /** 周期对齐方式 */
  periodAlignment: 'calendar' | 'rolling';
  /** 资产类型 */
  asset: AssetRef;
}
```

**字段详解：**
- `periodAlignment: 'calendar'`：按自然日历对齐。`P1M` 表示每月 1 日重置。
- `periodAlignment: 'rolling'`：从授权创建时间开始的滑动窗口。`P1M` 表示过去 30 天。

**求值算法：**

```pseudocode
function evaluate_amount_per_period(
    constraint: AmountPerPeriodConstraint,
    execution: PayExecution,
    receipts: PayReceipt[]   // 历史收据
): boolean {
    // 1. 确定当前周期的起止时间
    if (constraint.periodAlignment == 'calendar') {
        period_start = align_to_calendar(now(), constraint.period);
        period_end = period_start + parse_duration(constraint.period);
    } else {
        // rolling: 向前回溯一个周期
        period_start = now() - parse_duration(constraint.period);
        period_end = now();
    }

    // 2. 汇总该周期内已消费金额
    spent_in_period = sum(
        r.consumed.amount for r in receipts
        where r.settledAt >= period_start
          and r.settledAt < period_end
          and r.asset == constraint.asset
    );

    // 3. 验证本次执行不会超出周期上限
    if (spent_in_period + to_decimal(execution.amount) > to_decimal(constraint.maxAmountPerPeriod)) {
        return REJECT("period budget exceeded");
    }

    return ACCEPT;
}
```

**示例用例：** 每月最多消费 50 USDC 的 AI 服务订阅。

```json
{
  "kind": "amount_per_period",
  "maxAmountPerPeriod": "50000000",
  "period": "P1M",
  "periodAlignment": "calendar",
  "asset": {
    "kind": "erc20",
    "network": "eip155:1",
    "address": "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48",
    "symbol": "USDC",
    "decimals": 6
  }
}
```

---

#### 3.1.3 TotalBudgetConstraint — 总预算

**用途：** 限制整个授权生命周期内的累计消费总额。这是"花完就停"的硬上限。

```typescript
interface TotalBudgetConstraint {
  kind: 'total_budget';
  /** 总预算（字符串，原始精度） */
  totalBudget: string;
  /** 资产类型 */
  asset: AssetRef;
}
```

**求值算法：**

```pseudocode
function evaluate_total_budget(
    constraint: TotalBudgetConstraint,
    execution: PayExecution,
    receipts: PayReceipt[]
): boolean {
    // 1. 汇总历史所有已消费金额
    total_spent = sum(
        r.consumed.amount for r in receipts
        where r.authorizationHash == execution.authorizationRef.authorizationHash
          and r.asset == constraint.asset
    );

    // 2. 验证不超过总预算
    if (total_spent + to_decimal(execution.amount) > to_decimal(constraint.totalBudget)) {
        return REJECT("total budget exhausted");
    }

    return ACCEPT;
}
```

**示例用例：** Agent 在多个 AI API 上最多花费 500 USDC。

```json
{
  "kind": "total_budget",
  "totalBudget": "500000000",
  "asset": {
    "kind": "erc20",
    "network": "eip155:1",
    "address": "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48",
    "symbol": "USDC",
    "decimals": 6
  }
}
```

---

#### 3.1.4 FrequencyConstraint — 频率限制

**用途：** 限制单位时间内的执行次数。防止 Agent 被恶意服务诱导高频消费。

```typescript
interface FrequencyConstraint {
  kind: 'frequency';
  /** 时间窗口内最大执行次数 */
  maxExecutions: number;
  /** 时间窗口 (ISO 8601 duration) */
  window: ISODuration;
  /** 窗口类型 */
  windowType: 'rolling' | 'fixed';
}
```

**求值算法：**

```pseudocode
function evaluate_frequency(
    constraint: FrequencyConstraint,
    execution: PayExecution,
    receipts: PayReceipt[]
): boolean {
    // 1. 确定窗口
    if (constraint.windowType == 'rolling') {
        window_start = now() - parse_duration(constraint.window);
    } else {
        window_start = align_to_calendar(now(), constraint.window);
    }

    // 2. 计算窗口内已执行次数
    count_in_window = count(
        r for r in receipts
        where r.settledAt >= window_start
          and r.authorizationHash == execution.authorizationRef.authorizationHash
    );

    // 3. 验证不超频
    if (count_in_window >= constraint.maxExecutions) {
        return REJECT("frequency limit reached");
    }

    return ACCEPT;
}
```

**示例用例：** 每小时最多调用 10 次付费 API。

```json
{
  "kind": "frequency",
  "maxExecutions": 10,
  "window": "PT1H",
  "windowType": "rolling"
}
```

---

#### 3.1.5 ExecutionCountConstraint — 总执行次数

**用途：** 限制授权的总执行次数（不限时间，用完即止）。

```typescript
interface ExecutionCountConstraint {
  kind: 'execution_count';
  /** 最大执行次数 */
  maxCount: number;
}
```

**求值算法：**

```pseudocode
function evaluate_execution_count(
    constraint: ExecutionCountConstraint,
    execution: PayExecution,
    receipts: PayReceipt[]
): boolean {
    // 1. 统计已执行次数
    total_count = count(
        r for r in receipts
        where r.authorizationHash == execution.authorizationRef.authorizationHash
          and r.status == 'settled'
    );

    // 2. 验证不超总次数
    if (total_count >= constraint.maxCount) {
        return REJECT("execution count limit reached");
    }

    return ACCEPT;
}
```

**示例用例：** 允许 Agent 购买最多 12 次月度订阅（= 1 年）。

```json
{
  "kind": "execution_count",
  "maxCount": 12
}
```

---

#### 3.1.6 ExecutionWindowConstraint — 执行时间窗

**用途：** 定义允许执行的时间规律（如"仅工作日"、"每月 1-5 日"），适用于定期扣款等场景。

```typescript
interface ExecutionWindowConstraint {
  kind: 'execution_window';
  /** 允许的执行窗口规则（cron 表达式或结构化规则） */
  windows: ExecutionWindowRule[];
}

interface ExecutionWindowRule {
  /** 规则类型 */
  ruleType: 'cron' | 'day_of_month' | 'day_of_week';
  /**
   * cron:       标准 5 位 cron 表达式 (minute hour day month weekday)
   * day_of_month: 1-31 的数组
   * day_of_week:  0-6 的数组 (0=Sunday)
   */
  value: string | number[];
  /** 执行窗口持续时间（从匹配时刻起） */
  duration?: ISODuration;
}
```

**求值算法：**

```pseudocode
function evaluate_execution_window(
    constraint: ExecutionWindowConstraint,
    execution: PayExecution
): boolean {
    current_time = now();

    // 遍历所有规则，至少满足一个即可 (OR 语义)
    for rule in constraint.windows {
        if (rule.ruleType == 'cron') {
            if (cron_matches(rule.value, current_time, rule.duration)) {
                return ACCEPT;
            }
        }
        else if (rule.ruleType == 'day_of_month') {
            if (day_of_month(current_time) in rule.value) {
                return ACCEPT;
            }
        }
        else if (rule.ruleType == 'day_of_week') {
            if (day_of_week(current_time) in rule.value) {
                return ACCEPT;
            }
        }
    }

    return REJECT("outside execution window");
}
```

**示例用例：** 订阅扣款仅在每月 1 号执行。

```json
{
  "kind": "execution_window",
  "windows": [
    {
      "ruleType": "day_of_month",
      "value": [1],
      "duration": "P1D"
    }
  ]
}
```

---

#### 3.1.7 AllowedPayeesConstraint — 收款方白名单

**用途：** 限制授权只能向指定的收款方付款。在 Agent 自主消费场景中，用户可以指定信任的商户列表。

```typescript
interface AllowedPayeesConstraint {
  kind: 'allowed_payees';
  /** 允许的收款方列表 */
  payees: PartyRef[];
  /** 匹配模式 */
  matchMode: 'exact' | 'prefix';
}
```

**字段详解：**
- `matchMode: 'exact'`：收款方地址必须精确匹配列表中的某一项。
- `matchMode: 'prefix'`：支持前缀匹配，用于组织级别的授权（如允许某个地址前缀下的所有合约）。

**求值算法：**

```pseudocode
function evaluate_allowed_payees(
    constraint: AllowedPayeesConstraint,
    execution: PayExecution
): boolean {
    for allowed in constraint.payees {
        if (constraint.matchMode == 'exact') {
            if (execution.payee.kind == allowed.kind
                and execution.payee.value == allowed.value) {
                return ACCEPT;
            }
        }
        else if (constraint.matchMode == 'prefix') {
            if (execution.payee.kind == allowed.kind
                and starts_with(execution.payee.value, allowed.value)) {
                return ACCEPT;
            }
        }
    }

    return REJECT("payee not in allowed list");
}
```

**示例用例：** 只允许向 OpenAI 和 Anthropic 的地址付款。

```json
{
  "kind": "allowed_payees",
  "payees": [
    { "address": "0x1234...OpenAI" },
    { "address": "0x5678...Anthropic" }
  ],
  "matchMode": "exact"
}
```

---

#### 3.1.8 TimeWindowConstraint — 授权有效期

**用途：** 限制授权的绝对有效时间范围。超出时间范围后，即使其他约束全部满足也不能执行。

```typescript
interface TimeWindowConstraint {
  kind: 'time_window';
  /** 授权生效时间 (Unix 秒) */
  validAfter: UnixSeconds;
  /** 授权失效时间 (Unix 秒) */
  validBefore: UnixSeconds;
}
```

**求值算法：**

```pseudocode
function evaluate_time_window(
    constraint: TimeWindowConstraint,
    execution: PayExecution
): boolean {
    current_time = now();

    if (current_time < constraint.validAfter) {
        return REJECT("authorization not yet active");
    }

    if (current_time >= constraint.validBefore) {
        return REJECT("authorization expir

... [OUTPUT TRUNCATED - 50 chars omitted out of 50050 total] ...

of 104640 total] ...

UND_FAILED'            // 退款失败
  | 'INTERNAL_ERROR';          // 内部错误
```

**错误响应示例：**

```
HTTP 403 Forbidden
Content-Type: application/json

{
  "protocol": "app/1",
  "error": {
    "code": "CONSTRAINT_VIOLATED",
    "message": "PayExecution rejected: total budget exceeded",
    "constraintDetails": [
      { "constraintKind": "amount_max", "accepted": true },
      {
        "constraintKind": "total_budget",
        "accepted": false,
        "reason": "total spent 195000000 + 10000000 exceeds budget 200000000"
      }
    ]
  }
}
```

### 6.4 端点约定

| 端点 | 方法 | 用途 |
|---|---|---|
| `{resource_url}` | GET | 访问资源（触发 402 或携带 single auth） |
| `/app/authorize` | POST | 提交 bounded 授权 |
| `/app/execute` | POST | 提交 bounded 执行 |
| `/app/authorization/{id}` | GET | 查询授权状态及剩余 scope |
| `/app/authorization/{id}/receipts` | GET | 查询授权下所有收据 |
| `/app/refund` | POST | 提交退款 |

### 6.5 授权状态查询

```typescript
interface AuthorizationStatus {
  protocol: ProtocolVersion;
  authorizationId: string;
  status: 'active' | 'exhausted' | 'expired' | 'revoked';
  /** 剩余 scope 摘要 */
  remaining: {
    /** 剩余预算（如果有 total_budget 约束） */
    budget?: string;
    /** 剩余执行次数（如果有 execution_count 约束） */
    executionCount?: number;
    /** 当前周期剩余金额（如果有 amount_per_period 约束） */
    currentPeriodBudget?: string;
  };
  /** 已完成的执行次数 */
  totalExecutions: number;
  /** 已消费的总金额 */
  totalSpent: string;
}
```

---

## 7. 与 x402 / MPP / AP2 的对比

### 7.1 对比矩阵

| 维度 | x402 V2 (Intent) | MPP (IETF Intent) | AP2 (SD-JWT Constraint) | **App/1 Constraint** |
|---|---|---|---|---|
| **核心抽象** | PaymentIntent 枚举 | Challenge/Credential | Open/Closed Mandate | Constraint 组合 |
| **新场景适配** | 新增 intent 类型 | 新增 mechanism | 可能需新 mandate 字段 | **约束组合，零协议变更** |
| **表达力** | 5 种 intent | ~3 种 mechanism | 2 种 mandate × 字段 | **255 种组合（8 约束）** |
| **Agent 自主消费** | ❌ 需新 intent | ❌ 未考虑 | ✅ Open Mandate | **✅ 一等公民** |
| **学习曲线** | 低（枚举直觉） | 低 | 中 | **中-高（约束组合思维）** |
| **钱包 UI 展示** | 容易（每种 intent 固定 UI） | 容易 | 中 | **困难（需 constraint→UI 映射）** |
| **协议体积** | 随 intent 线性增长 | 随 mechanism 增长 | 中等 | **固定（8 约束类型）** |
| **凭证格式** | 链上签名 | 灵活 | SD-JWT | **灵活（6 种 CredentialKind）** |
| **传输层** | HTTP 402 | HTTP 402 (IETF) | 卡网络协议 | **HTTP 402 + POST 端点** |
| **Authorization-Execution 分离** | ❌ 单对象 | ❌ 单对象 | ✅ | **✅ 一等对象** |
| **跨意图字段复用** | ❌ 各 intent 独立 | ❌ | 部分 | **✅ 约束天然正交** |
| **互操作性** | x402 生态 | IETF 标准化 | 卡网络 | **需翻译层** |
| **安全模型** | 签名验证 | 多层 | SD-JWT 选择性披露 | **fail-closed + 约束求值器** |
| **协议演进** | 新增 intent（不兼容风险） | IETF 流程 | Google 主导 | **新增约束（向后兼容）** |

### 7.2 详细分析

#### 7.2.1 与 x402 V2 对比

**x402 优势：**
- 直觉性强，开发者看到 `ExactPaymentIntent` 立即理解
- 生态已有一定基础（Coinbase x402 SDK）
- 每种 intent 的验证逻辑独立封装，代码可读性好

**x402 劣势：**
- 每新增一个场景需要修改协议（新 intent = breaking change 风险）
- `subscription` 和 `channel` 有大量字段重复
- 无法表达"Agent 自主消费"——这不是任何现有 intent

**Constraint Model 的差异化：**
- 不做分类，只做约束。用户不需要选择"这是订阅还是通道"
- Agent 可以在一个授权内自主决定付给谁、付多少、付几次——只要不超出约束
- 协议本体不随场景增长

#### 7.2.2 与 MPP (IETF) 对比

**MPP 优势：**
- IETF 标准化路径，可能成为 Web 标准
- HTTP 原生集成（`WWW-Authenticate` / `Authorization` header）
- 已有 mechanism 扩展机制

**MPP 劣势：**
- 强依赖 HTTP 请求-响应模型，不适合 IM/异步场景
- mechanism 扩展本质上还是"新增 intent"
- 没有 Agent 自主消费概念

**Constraint Model 的差异化：**
- 不绑定 HTTP（可适配 IM、A2A、WebSocket）
- Authorization 和 Execution 分离，天然支持异步
- 约束组合比 mechanism 扩展更灵活

#### 7.2.3 与 AP2 (Google Agentic Commerce) 对比

**AP2 优势：**
- Google 背书，卡网络集成
- SD-JWT 选择性披露，隐私性好
- Open/Closed Mandate 已经有约束思想

**AP2 劣势：**
- 深度绑定卡网络（Visa/Mastercard），加密原生场景适配差
- 约束定义不够形式化（没有独立的 constraint type 系统）
- 闭源生态

**Constraint Model 的差异化：**
- 加密原生，支持链上凭证
- 形式化的约束类型系统（8 种 kind，明确的求值算法）
- 开放协议，不绑定特定网络

#### 7.2.4 与 Intent Model（姊妹方案）对比

**Intent Model 优势：**
- 与 x402/MPP 概念兼容，迁移成本低
- 钱包 UI 展示简单（每种 intent 有固定 UI 模板）
- 开发者学习曲线平缓

**Intent Model 劣势：**
- Intent 枚举随场景增长
- 跨 intent 字段重复
- Agent 自主消费需要发明新 intent

**Constraint Model 的差异化：**
- 表达力更强（255 种组合 vs 5 种 intent）
- 协议本体更精简
- Agent 自主消费是一等公民
- 代价：学习曲线更陡，UI 展示更复杂

---

## 8. 安全模型

### 8.1 Fail-Closed 策略

**核心原则：未知约束 = 拒绝执行。**

这是约束模型最重要的安全决策。当 ConstraintEvaluator 遇到无法识别的 `kind` 值时，**必须拒绝**，而不是忽略。

**为什么不能 fail-open（忽略未知约束）？**

```
攻击场景：

1. Payer 创建 PayAuthorization，包含约束:
   [amount_max(10), total_budget(100), custom_risk_limit(...)]

2. 旧版 Evaluator 不认识 'custom_risk_limit'

3. 如果 fail-open：Evaluator 忽略 custom_risk_limit，
   → Agent 绕过了 Payer 有意施加的风险约束
   → Payer 的资金面临超出预期的风险

4. 如果 fail-closed（本协议的策略）：Evaluator 拒绝所有执行
   → Agent 必须使用支持所有约束的 Evaluator
   → 安全但可能导致暂时不可用
```

**实现要求：**

```typescript
// ConstraintEvaluator 实现必须包含此检查
function validateKnownConstraints(constraints: Constraint[]): void {
    const KNOWN_KINDS: Set<string> = new Set([
        'amount_max', 'amount_per_period', 'total_budget',
        'frequency', 'execution_count', 'execution_window',
        'allowed_payees', 'time_window'
    ]);

    for (const c of constraints) {
        if (!KNOWN_KINDS.has(c.kind)) {
            throw new UnknownConstraintError(
                `Unknown constraint kind '${c.kind}'. ` +
                `This evaluator supports: ${[...KNOWN_KINDS].join(', ')}`
            );
        }
    }
}
```

### 8.2 ConstraintEvaluator 作为信任核心

```
┌─────────────────────────────────────────────────────────┐
│                    信任模型                              │
│                                                         │
│  Payer 信任 →  ConstraintEvaluator  ← Agent 依赖       │
│                      │                                  │
│               ┌──────┴──────┐                           │
│               │ 评估职责    │                           │
│               │ 1. 验证签名 │                           │
│               │ 2. 评估约束 │                           │
│               │ 3. 追踪状态 │                           │
│               │ 4. 生成收据 │                           │
│               └─────────────┘                           │
│                                                         │
│  Evaluator 可以运行在:                                  │
│  • Facilitator 服务器（最常见）                          │
│  • 链上智能合约（最高信任度）                            │
│  • Payee 端（Payee 自行验证）                            │
│  • Payer 端（Payer 本地验证，离线场景）                   │
└─────────────────────────────────────────────────────────┘
```

**Evaluator 的安全属性：**

| 属性 | 要求 |
|---|---|
| **正确性** | 约束评估结果必须与规范定义一致 |
| **完整性** | 每次执行前必须评估所有约束，不能跳过 |
| **原子性** | 评估+状态更新必须原子执行（防 double-spend） |
| **不可篡改** | 收据一旦生成，consumed 字段不可回溯修改 |
| **审计性** | 所有评估结果（ACCEPT/REJECT）必须记录，可审计 |

### 8.3 授权链防篡改

```
PayAuthorization 的完整性保护:

1. authorizationHash = SHA-256(canonical_json(authorization 所有字段除 payerSignature))
2. payerSignature = sign(authorizationHash, payer_private_key)
3. 验证: verify(payerSignature, authorizationHash, payer_public_key) == true

PayExecution 的完整性保护:

1. executionHash = SHA-256(canonical_json(execution 所有字段除 executorSignature))
2. executorSignature = sign(executionHash, executor_private_key)
3. 验证: verify(executorSignature, executionHash, executor_public_key) == true

关联验证:

execution.authorizationRef.authorizationHash == authorization.authorizationHash
→ 确保 Execution 引用的 Authorization 未被篡改
```

### 8.4 Scope 削减重放攻击

**攻击场景：** 攻击者截获一个 PayExecution，在约束评估器处理前重复提交。

**防御措施：**

```typescript
// 执行去重检查
function checkReplay(execution: PayExecution, receipts: PayReceipt[]): boolean {
    // 1. executionId 唯一性检查
    for (const r of receipts) {
        if (r.executionRef?.executionId === execution.executionId) {
            return true; // 重放！
        }
    }

    // 2. executionHash 唯一性检查（更强）
    for (const r of receipts) {
        if (r.executionRef?.executionHash === execution.executionHash) {
            return true; // 重放！
        }
    }

    return false; // 非重放
}
```

### 8.5 Agent 密钥泄露的损害控制

在约束模型中，即使 Agent 的签名密钥被泄露，损害也被**约束边界**限制：

```
Agent 密钥泄露的最大损害 = min(
    所有 total_budget 约束的剩余金额,
    所有 amount_max 约束的单笔上限 × 所有 execution_count 约束的剩余次数,
    所有 amount_per_period 约束的周期上限
)
```

**与传统模型对比：**

| 模型 | Agent 密钥泄露损害 |
|---|---|
| 无约束全权委托 | 钱包全部资产 |
| x402 exact (单次) | 单笔金额 |
| x402 subscription | 剩余订阅期 × 每期金额 |
| **Constraint Model** | **约束组合的最小包络** |

约束越多、越紧，泄露损害越小。这是约束模型在安全性上的核心优势。

### 8.6 约束验证器单点风险

ConstraintEvaluator 是约束模型的单一信任点（Single Point of Trust）。如果 Evaluator 被攻陷，所有约束形同虚设。

**缓解措施：**

1. **多方验证**：Payer 可以要求多个 Evaluator 独立验证（如 Facilitator + 链上合约双重验证）
2. **链上最终验证**：即使 off-chain Evaluator 出错，链上合约可以做最终约束检查
3. **收据审计**：Payer 可以异步审计所有收据，发现违规后追责
4. **Evaluator 信誉系统**：通过历史行为建立 Evaluator 信誉评分

---

## 9. 优势与局限

### 9.1 优势

#### 9.1.1 约束组合表达力远超 Intent 枚举

```
Intent 模型的表达力 = |IntentTypes|
                     = 5 (exact, subscription, channel, metered, escrow)

Constraint 模型的表达力 = 2^|ConstraintTypes| - 1  (非空子集)
                        = 2^8 - 1
                        = 255

表达力提升: 255 / 5 = 51 倍
```

而且每种约束类型的参数空间是连续的（金额、时间、次数都是数值），实际表达力是无限的。

#### 9.1.2 协议本体不随场景增长

```
Intent 模型:
  v1: exact, subscription         → 2 种 intent
  v2: + channel, metered          → 4 种 intent
  v3: + escrow                    → 5 种 intent
  v4: + agent_autonomous          → 6 种 intent  ← 协议膨胀
  v5: + tip, donation, streaming  → 9 种 intent  ← 持续膨胀

Constraint 模型:
  v1: 8 种约束类型                → 255 种组合
  v2: + 1 种约束 (e.g. geo_fence) → 511 种组合  ← 指数增长但协议仅加 1 类型
  v3: + 1 种约束                  → 1023 种组合
```

#### 9.1.3 Agent 自主消费是一等公民

在约束模型中，Agent 自主消费不需要特殊处理——它就是 `scope=bounded` + 约束组合：

```
传统消费（用户选择商品）:
  约束 = [amount_max, allowed_payees(1个)]

Agent 自主消费（Agent 选择商品和商户）:
  约束 = [amount_max, total_budget, allowed_payees(多个), frequency]

二者都是同一个 PayAuthorization 结构，没有任何特殊路径。
```

#### 9.1.4 跨场景约束复用

```typescript
// 同一个 AmountMaxConstraint 实现用于:
// - 一次性支付的金额验证
// - 订阅每期金额上限
// - 通道单笔上限
// - 按量计费单笔上限
// - Agent 自主消费单笔上限

// 一处实现，五处复用，一次测试，五处覆盖
```

### 9.2 局限

#### 9.2.1 学习曲线陡峭

```
Intent 模型的开发者体验:
  "我要做订阅支付" → 用 SubscriptionPaymentIntent → 填 5 个字段 → 完成

Constraint 模型的开发者体验:
  "我要做订阅支付" → 思考需要哪些约束 → amount_per_period + execution_count
  + execution_window + allowed_payees + time_window → 配置 5 个约束的参数 → 完成

开发者需要从 "选择模板" 思维切换到 "组合约束" 思维。
```

**缓解方案：** 提供高层 SDK 封装：

```typescript
// 约束组合的便捷构造器
const auth = AppPayment.authorization()
    .subscription({
        amount: '20 USDC',
        period: 'monthly',
        maxPeriods: 12,
        payee: '0xSELLER'
    })
    .build();

// 内部自动展开为 5 个约束
```

#### 9.2.2 钱包 UI 展示困难

Intent 模型的 UI 简单明了：

```
┌────────────────────────────┐
│  📋 订阅支付授权            │
│  金额: 20 USDC / 月        │
│  周期: 12 个月             │
│  商户: AI翻译服务           │
│  [确认] [取消]             │
└────────────────────────────┘
```

Constraint 模型需要将任意约束组合渲染为人类可读：

```
┌────────────────────────────────────────┐
│  🔒 支付授权 (5 个约束)                │
│                                        │
│  ① 单笔上限: ≤ 10 USDC               │
│  ② 总预算:   ≤ 200 USDC              │
│  ③ 允许商户: OpenAI, Anthropic,       │
│              Perplexity               │
│  ④ 频率:    ≤ 50 次/天               │
│  ⑤ 有效期:  7 天                      │
│                                        │
│  [确认] [取消]                         │
└────────────────────────────────────────┘
```

**缓解方案：** 约束→场景推断引擎：

```typescript
function inferScenarioLabel(constraints: Constraint[]): string {
    const kinds = new Set(constraints.map(c => c.kind));

    if (kinds.has('amount_per_period') && kinds.has('execution_count')) {
        return '订阅支付';
    }
    if (kinds.has('total_budget') && !kinds.has('amount_per_period')) {
        return '预算授权';
    }
    if (kinds.has('allowed_payees') && kinds.size >= 3) {
        return 'Agent 自主消费';
    }

    return '自定义约束授权';
}
```

#### 9.2.3 与 Stripe/x402 互操作需要翻译

```
Constraint Model ←→ Intent Model 翻译:

正向（Constraint → Intent）:
  [amount_per_period + execution_count + execution_window + allowed_payees]
  → 推断为 SubscriptionPaymentIntent
  → 填充 intent 特有字段

反向（Intent → Constraint）:
  SubscriptionPaymentIntent { amount, period, maxPeriods, payee }
  → [amount_per_period(amount, period),
     execution_count(maxPeriods),
     allowed_payees([payee])]

正向翻译存在信息丢失风险（多种约束组合可能映射到同一 intent）。
反向翻译总是无损的（intent 是约束组合的子集）。
```

#### 9.2.4 Evaluator 是单点复杂度

```
Intent 模型:  每种 intent 的验证器独立简单
              SubscriptionValidator: ~100 行
              ChannelValidator: ~80 行
              合计 ~500 行

Constraint 模型: evaluateAll() + 8 个约束求值器 + 历史查询 + 并发控制
                 ~800 行核心代码
                 + 约束交互测试（组合爆炸）

测试复杂度:
  Intent:    5 × ~20 个测试用例 = ~100
  Constraint: 8 × ~15 + 组合测试 ~100 = ~220 个测试用例
```

---

## 10. 附录

### 10.1 完整 TypeScript 类型定义汇总

以下是协议所有类型的完整定义，可直接用于 SDK 实现：

```typescript
// ═══════════════════════════════════════════════════════════
// App Payment Protocol — Constraint Model
// Version: app/1
// Complete Type Definitions
// ═══════════════════════════════════════════════════════════

// ─── Protocol ──────────────────────────────────────────────
type ProtocolVersion = 'app/1';

// ─── Primitives ────────────────────────────────────────────
type Hash256 = string;
type UnixSeconds = number;
type ISODuration = string;

// ─── Party ─────────────────────────────────────────────────
interface PartyRef {
  address: string;
  name?: string;
}

// ─── Asset ─────────────────────────────────────────────────
interface AssetRef {
  contract: string;
  symbol?: string;
  decimals?: number;
}

// ─── Credential ────────────────────────────────────────────
type CredentialKind =
  | 'evm-tx'
  | 'evm-permit'
  | 'evm-permit2'
  | 'solana-tx'
  | 'sd-jwt'
  | 'lightning-invoice';

interface PaymentCredential {
  kind: CredentialKind;
  data: string;
}

// ─── References ────────────────────────────────────────────
interface OfferRef {
  offerId: string;
  offerHash: Hash256;
}

interface AuthorizationRef {
  authorizationId: string;
  authorizationHash: Hash256;
}

interface ExecutionRef {
  executionId: string;
  executionHash: Hash256;
}

// ─── Execution Context ────────────────────────────────────
interface ExecutionContext {
  subscriptionPeriod?: number;
  channelSequence?: number;
  meterReading?: {
    metric: string;
    value: number;
    unit: string;
  };
}

// ─── Constraints (Core Innovation) ─────────────────────────
interface AmountMaxConstraint {
  kind: 'amount_max';
  maxAmount: string;
  asset: AssetRef;
}

interface AmountPerPeriodConstraint {
  kind: 'amount_per_period';
  maxAmountPerPeriod: string;
  period: ISODuration;
  periodAlignment: 'calendar' | 'rolling';
  asset: AssetRef;
}

interface TotalBudgetConstraint {
  kind: 'total_budget';
  totalBudget: string;
  asset: AssetRef;
}

interface FrequencyConstraint {
  kind: 'frequency';
  maxExecutions: number;
  window: ISODuration;
  windowType: 'rolling' | 'fixed';
}

interface ExecutionCountConstraint {
  kind: 'execution_count';
  maxCount: number;
}

interface ExecutionWindowRule {
  ruleType: 'cron' | 'day_of_month' | 'day_of_week';
  value: string | number[];
  duration?: ISODuration;
}

interface ExecutionWindowConstraint {
  kind: 'execution_window';
  windows: ExecutionWindowRule[];
}

interface AllowedPayeesConstraint {
  kind: 'allowed_payees';
  payees: PartyRef[];
  matchMode: 'exact' | 'prefix';
}

interface TimeWindowConstraint {
  kind: 'time_window';
  validAfter: UnixSeconds;
  validBefore: UnixSeconds;
}

type Constraint =
  | AmountMaxConstraint
  | AmountPerPeriodConstraint
  | TotalBudgetConstraint
  | FrequencyConstraint
  | ExecutionCountConstraint
  | ExecutionWindowConstraint
  | AllowedPayeesConstraint
  | TimeWindowConstraint;

type ConstraintKind = Constraint['kind'];

// ─── Price Tier ────────────────────────────────────────────
interface PriceTier {
  upTo: number;
  unitPrice: string;
}

// ─── PaymentOffer ──────────────────────────────────────────
interface PaymentOffer {
  protocol: ProtocolVersion;
  offerId: string;
  offerHash: Hash256;
  payee: PartyRef;
  description: string;
  price?: {
    amount: string;
    asset: AssetRef;
  };
  pricing?: {
    model: 'fixed' | 'per_unit' | 'tiered' | 'dynamic';
    unitPrice?: string;
    unit?: string;
    tiers?: PriceTier[];
    asset: AssetRef;
  };
  requiredConstraints?: Constraint[];
  acceptedCredentials: CredentialKind[];
  acceptedAssets: AssetRef[];
  createdAt: UnixSeconds;
  validBefore: UnixSeconds;
  facilitator?: PartyRef;
}

// ─── PayAuthorization ──────────────────────────────────────
interface PayAuthorization {
  protocol: ProtocolVersion;
  authorizationId: string;
  authorizationHash: Hash256;
  offerRef?: OfferRef;
  payer: PartyRef;
  authorizedExecutor: PartyRef;
  scope: 'single' | 'bounded';
  constraints?: Constraint[];
  credentialKind: CredentialKind;
  credential?: PaymentCredential;
  signedAt: UnixSeconds;
  validBefore: UnixSeconds;
  payerSignature: string;
  facilitator?: PartyRef;
}

// ─── PayExecution ──────────────────────────────────────────
interface PayExecution {
  protocol: ProtocolVersion;
  executionId: string;
  executionHash: Hash256;
  authorizationRef: AuthorizationRef;
  payee: PartyRef;
  amount: string;
  asset: AssetRef;
  credential: PaymentCredential;
  executor: PartyRef;
  executorSignature: string;
  signedAt: UnixSeconds;
  context?: ExecutionContext;
  memo?: string;
}

// ─── PayReceipt ────────────────────────────────────────────
interface PayReceipt {
  protocol: ProtocolVersion;
  receiptId: string;
  receiptHash: Hash256;
  authorizationRef: AuthorizationRef;
  executionRef?: ExecutionRef;
  status: 'settled' | 'failed' | 'pending';
  settledAmount: string;
  asset: AssetRef;
  payee: PartyRef;
  consumed: {
    amount: string;
    occurrenceIndex: number;
    cumulativeAmount: string;
    cumulativeCount: number;
  };
  txHash?: string;
  network?: string;
  blockNumber?: number;
  settledAt: UnixSeconds;
  issuerSignature: string;
  issuer: PartyRef;
  failureReason?: string;
  /** Buyer 用此 ID 构造 AccessProof */
  accessTokenId?: string;
}

// ─── AccessProof ───────────────────────────────────────────
// AccessProof 由 Buyer（Payer）构造：
//   1. Facilitator 返回 PayReceipt，其中包含 accessTokenId
//   2. Buyer 用 accessTokenId + 自己的钱包签名构造 AccessProof
//   3. Buyer 向 Payee 出示 AccessProof 以访问资源
interface AccessProof {
  protocol: ProtocolVersion;
  accessProofId: string;
  accessProofHash: Hash256;
  /** PayReceipt 中返回的 accessToken 标识 */
  accessTokenId: string;
  receiptRef: {
    receiptId: string;
    receiptHash: Hash256;
  };
  resource: {
    kind: 'api' | 'content' | 'download' | 'stream' | 'custom';
    uri: string;
    quota?: {
      total: number;
      remaining: number;
      unit: string;
    };
  };
  /** 构造方 = Buyer（Payer） */
  payer: PartyRef;
  validAfter: UnixSeconds;
  validBefore: UnixSeconds;
  /** Buyer 的钱包签名 */
  payerSignature: string;
}

// ─── Refund ────────────────────────────────────────────────
interface RefundAuthorization {
  protocol: ProtocolVersion;
  refundAuthorizationId: string;
  refundAuthorizationHash: Hash256;
  originalAuthorizationRef: AuthorizationRef;
  originalExecutionRef?: ExecutionRef;
  originalReceiptRef: {
    receiptId: string;
    receiptHash: Hash256;
  };
  refundInitiator: PartyRef;
  refundRecipient: PartyRef;
  refundAmount: string;
  asset: AssetRef;
  reason: 'requested_by_payer' | 'service_failure' | 'dispute_resolved' | 'partial_usage' | 'other';
  reasonDescription?: string;
  scope: 'full' | 'partial';
  credentialKind: CredentialKind;
  credential?: PaymentCredential;
  signedAt: UnixSeconds;
  validBefore: UnixSeconds;
  initiatorSignature: string;
}

interface RefundExecution {
  protocol: ProtocolVersion;
  refundExecutionId: string;
  refundExecutionHash: Hash256;
  refundAuthorizationRef: {
    refundAuthorizationId: string;
    refundAuthorizationHash: Hash256;
  };
  refundRecipient: PartyRef;
  refundAmount: string;
  asset: AssetRef;
  credential: PaymentCredential;
  executor: PartyRef;
  executorSignature: string;
  signedAt: UnixSeconds;
  memo?: string;
}

interface RefundReceipt {
  protocol: ProtocolVersion;
  refundReceiptId: string;
  refundReceiptHash: Hash256;
  refundAuthorizationRef: {
    refundAuthorizationId: string;
    refundAuthorizationHash: Hash256;
  };
  refundExecutionRef: {
    refundExecutionId: string;
    refundExecutionHash: Hash256;
  };
  originalReceiptRef: {
    receiptId: string;
    receiptHash: Hash256;
  };
  status: 'settled' | 'failed' | 'pending';
  settledAmount: string;
  asset: AssetRef;
  refundRecipient: PartyRef;
  txHash?: string;
  network?: string;
  blockNumber?: number;
  settledAt: UnixSeconds;
  issuerSignature: string;
  issuer: PartyRef;
  restored?: {
    amount: string;
    occurrenceIndex: number;
  };
  failureReason?: string;
}

// ─── Evaluation ────────────────────────────────────────────
interface ConstraintEvaluation {
  constraintKind: string;
  accepted: boolean;
  reason?: string;
}

interface EvaluationResult {
  accepted: boolean;
  details: ConstraintEvaluation[];
  rejectionReason?: string;
}

// ─── Authorization Status ──────────────────────────────────
interface AuthorizationStatus {
  protocol: ProtocolVersion;
  authorizationId: string;
  status: 'active' | 'exhausted' | 'expired' | 'revoked';
  remaining: {
    budget?: string;
    executionCount?: number;
    currentPeriodBudget?: string;
  };
  totalExecutions: number;
  totalSpent: string;
}

// ─── Error ─────────────────────────────────────────────────
type AppErrorCode =
  | 'INVALID_AUTHORIZATION'
  | 'AUTHORIZATION_EXPIRED'
  | 'EXECUTOR_NOT_AUTHORIZED'
  | 'CONSTRAINT_VIOLATED'
  | 'UNKNOWN_CONSTRAINT'
  | 'CREDENTIAL_INVALID'
  | 'INSUFFICIENT_FUNDS'
  | 'ASSET_NOT_ACCEPTED'
  | 'OFFER_EXPIRED'
  | 'EXECUTION_FAILED'
  | 'REFUND_FAILED'
  | 'INTERNAL_ERROR';

interface AppPaymentError {
  protocol: ProtocolVersion;
  error: {
    code: AppErrorCode;
    message: string;
    constraintDetails?: ConstraintEvaluation[];
  };
}
```

### 10.2 Canonical JSON 序列化规范

为确保哈希计算的确定性，所有协议对象在计算哈希前必须按以下规则序列化：

```
Canonical JSON 规则:
1. 键按 UTF-8 字节序排序
2. 无多余空白符（compact format）
3. 数字不使用科学计数法
4. 字符串使用 UTF-8 编码，特殊字符用 \uXXXX 转义
5. 无 BOM
6. 排除签名字段（*Signature, payerSignature, executorSignature, 等）
```

```typescript
function canonicalJSON(obj: Record<string, unknown>, excludeKeys: string[]): string {
    const sortedKeys = Object.keys(obj)
        .filter(k => !excludeKeys.includes(k))
        .sort();

    const parts: string[] = [];
    for (const key of sortedKeys) {
        const value = obj[key];
        if (value === undefined) continue;

        let serialized: string;
        if (value !== null && typeof value === 'object' && !Array.isArray(value)) {
            serialized = canonicalJSON(value as Record<string, unknown>, []);
        } else {
            serialized = JSON.stringify(value);
        }
        parts.push(`"${key}":${serialized}`);
    }

    return `{${parts.join(',')}}`;
}

function computeHash(obj: Record<string, unknown>, excludeKeys: string[]): Hash256 {
    const canonical = canonicalJSON(obj, excludeKeys);
    return sha256Hex(new TextEncoder().encode(canonical));
}
```

### 10.3 约束兼容性矩阵

以下矩阵展示 8 种约束在不同场景下的组合建议：

```
约束 \ 场景        | exact | sub | channel | metered | escrow | agent |
─────────────────┼───────┼─────┼─────────┼─────────┼────────┼───────┤
amount_max        | ✓ (=) | ✓   | ✓       | ✓       | ✓ ★(=) | ✓     |
amount_per_period |       | ✓ ★ |         |         |        | ○     |
total_budget      |       | ○   | ✓ ★     | ✓ ★     |        | ✓ ★   |
frequency         |       |     | ○       | ○       |        | ✓     |
execution_count   |       | ✓   | ○       |         | ✓ (=1) | ○     |
execution_window  |       | ✓   |         |         |        | ○     |
allowed_payees    |       | ✓   | ✓       | ○       | ✓      | ✓ ★   |
time_window       |       | ✓   | ✓       | ✓       | ✓ ★    | ✓     |

图例: ✓ = 推荐   ★ = 核心约束   ○ = 可选   (空) = 通常不需要   (=) = 精确值

escrow 说明: 担保场景 = 全额锁定 + Evaluator 判定通过/失败 + 全额释放或全额退款。
约束组合: amount_max(=精确金额) + execution_count(1) + time_window(截止期限) + allowed_payees(收款方)。
无分阶段释放、无里程碑机制——Evaluator 做二元判定（pass → 全额释放，fail → 全额退款）。
```

### 10.4 版本演进路线

```
app/1 (当前版本)
├── 8 种约束类型
├── 2 种 scope (single / bounded)
└── 6 种 CredentialKind

app/1.1 (计划)
├── + geo_fence 约束 (地理围栏)
├── + content_type 约束 (限制购买的内容类型)
└── + 约束模板注册表

app/2 (远期)
├── + 约束嵌套 (OR 语义, 目前只有 AND)
├── + 动态约束 (运行时由 Oracle 调整约束参数)
├── + 链上 ConstraintEvaluator 标准合约
└── + 跨链授权传递
```

### 10.5 与 Intent Model 的互操作翻译器

```typescript
// ═══════════════════════════════════════════════════════════
// Constraint ↔ Intent 翻译器
// ═══════════════════════════════════════════════════════════

/**
 * 将 Constraint 组合翻译为最匹配的 Intent 类型。
 * 用于与 x402/MPP 互操作。
 *
 * 注意：这是有损翻译，多种约束组合可能映射到同一 intent。
 */
function constraintsToIntent(
    scope: 'single' | 'bounded',
    constraints: Constraint[]
): { intentKind: string; confidence: number } {
    const kinds = new Set(constraints.map(c => c.kind));

    // single scope → exact or escrow
    // escrow = 全额锁定 + Evaluator 判定 pass/fail + 全额释放或全额退款（无里程碑/分阶段释放）
    if (scope === 'single') {
        if (kinds.has('time_window') &&
            constraints.some(c =>
                c.kind === 'time_window' &&
                (c as TimeWindowConstraint).validBefore -
                (c as TimeWindowConstraint).validAfter > 86400
            )) {
            // 担保场景：长有效期 + 精确金额 = 全额锁定，等待 Evaluator 二元判定
            return { intentKind: 'escrow', confidence: 0.7 };
        }
        return { intentKind: 'exact', confidence: 0.95 };
    }

    // bounded scope → 推断 intent
    if (kinds.has('amount_per_period') && kinds.has('execution_count')) {
        return { intentKind: 'subscription', confidence: 0.9 };
    }

    if (kinds.has('total_budget') && kinds.has('allowed_payees') && !kinds.has('amount_per_period')) {
        if (kinds.has('frequency')) {
            return { intentKind: 'agent_autonomous', confidence: 0.85 };
        }
        return { intentKind: 'channel', confidence: 0.8 };
    }

    if (kinds.has('amount_max') && kinds.has('total_budget') && !kinds.has('allowed_payees')) {
        return { intentKind: 'metered', confidence: 0.75 };
    }

    return { intentKind: 'custom_bounded', confidence: 0.5 };
}

/**
 * 将 Intent 翻译为等价的 Constraint 组合。
 * 这是无损翻译（intent 是约束组合的子集）。
 */
function intentToConstraints(
    intentKind: string,
    params: Record<string, unknown>
): { scope: 'single' | 'bounded'; constraints: Constraint[] } {
    switch (intentKind) {
        case 'exact':
            return {
                scope: 'single',
                constraints: [{
                    kind: 'amount_max',
                    maxAmount: params.amount as string,
                    asset: params.asset as AssetRef
                }]
            };

        case 'subscription':
            return {
                scope: 'bounded',
                constraints: [
                    {
                        kind: 'amount_per_period',
                        maxAmountPerPeriod: params.amount as string,
                        period: params.period as ISODuration,
                        periodAlignment: 'calendar',
                        asset: params.asset as AssetRef
                    },
                    {
                        kind: 'execution_count',
                        maxCount: params.maxPeriods as number
                    },
                    {
                        kind: 'allowed_payees',
                        payees: [params.payee as PartyRef],
                        matchMode: 'exact'
                    },
                    {
                        kind: 'time_window',
                        validAfter: params.validAfter as UnixSeconds,
                        validBefore: params.validBefore as UnixSeconds
                    }
                ]
            };

        case 'channel':
            return {
                scope: 'bounded',
                constraints: [
                    {
                        kind: 'amount_max',
                        maxAmount: params.maxPerExecution as string,
                        asset: params.asset as AssetRef
                    },
                    {
                        kind: 'total_budget',
                        totalBudget: params.totalBudget as string,
                        asset: params.asset as AssetRef
                    },
                    {
                        kind: 'allowed_payees',
                        payees: [params.payee as PartyRef],
                        matchMode: 'exact'
                    },
                    {
                        kind: 'time_window',
                        validAfter: params.validAfter as UnixSeconds,
                        validBefore: params.validBefore as UnixSeconds
                    }
                ]
            };

        case 'metered':
            return {
                scope: 'bounded',
                constraints: [
                    {
                        kind: 'amount_max',
                        maxAmount: params.maxPerExecution as string,
                        asset: params.asset as AssetRef
                    },
                    {
                        kind: 'total_budget',
                        totalBudget: params.totalBudget as string,
                        asset: params.asset as AssetRef
                    },
                    {
                        kind: 'time_window',
                        validAfter: params.validAfter as UnixSeconds,
                        validBefore: params.validBefore as UnixSeconds
                    }
                ]
            };

        default:
            throw new Error(`Unknown intent kind: ${intentKind}`);
    }
}
```

### 10.6 术语表

| 术语 | 英文 | 定义 |
|---|---|---|
| 约束 | Constraint | 一个独立的、可评估的授权限制维度 |
| 约束组合 | Constraint Composition | 多个约束的 AND 组合，构成完整的授权边界 |
| 授权范围 | Scope | 授权的执行模式：单次(single)或受约束多次(bounded) |
| 授权 | PayAuthorization | 付款方创建的支付授权对象 |
| 执行 | PayExecution | 在授权边界内的单次支付执行 |
| 收据 | PayReceipt | 支付完成后的确认凭证 |
| 约束求值器 | ConstraintEvaluator | 验证 PayExecution 是否满足所有约束的运行时组件 |
| Scope 削减 | Scope Reduction | 每次执行后授权剩余空间的收缩 |
| 失败关闭 | Fail-Closed | 遇到未知情况默认拒绝的安全策略 |
| 授权执行方 | AuthorizedExecutor | 被 Payer 授权可使用该授权的 Agent 或 Facilitator |
| 报价 | PaymentOffer | 卖方发布的价格和接受条件 |
| 访问凭证 | AccessProof | 支付完成后由 Buyer 构造的资源访问权（基于 PayReceipt 中的 accessTokenId + 钱包签名） |

---

> **文档结束**
>
> App Payment Protocol — Constraint Model v0.1 Draft
> 协议版本: `app/1`
> 最后更新: 2026-05-12