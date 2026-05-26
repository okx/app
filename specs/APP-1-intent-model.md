# App Payment Protocol — Intent Model (APP/1)

> 版本: 1.0.0-draft
> 日期: 2026-05-12
> 状态: 设计提案 (Design Proposal)
> 作者: AI Payment Research Group

---
## 目录

1. 设计哲学与动机
2. 协议架构
3. 核心数据结构
   - 3.0 基础类型定义
   - 3.1 PaymentOffer
   - 3.2 PaymentIntent — 五种意图
   - 3.3 SigningHint
   - 3.4 PaymentMandate + PaymentCredential
   - 3.5 PaymentReceipt
4. AccessProof — 访问证明
5. 退款协议
   - 5.1 RefundCredential — 退款凭证类型
   - 5.2 PaymentRefund — Seller 主动退款
   - 5.3 RefundReceipt — 退款收据
   - 5.4 跨意图退款矩阵
   - 5.5 退款设计约束
6. 场景示例
   - 6.1 ExactIntent — 精确支付场景
   - 6.2 MeteredIntent — 计量支付场景
   - 6.3 ChannelIntent — 通道支付场景
   - 6.4 EscrowIntent — 托管支付场景
   - 6.5 SubscriptionIntent — 订阅支付场景
   - 6.6 订阅 Charge-by-Seller 流程
   - 6.7 退款流程示例
   - 6.8 卡支付场景 (Mastercard)
7. Facilitator 统一 API
8. 与 x402 / MPP 的对比
9. 安全模型
10. 优势与局限
11. 附录

---
## 1. 设计哲学与动机

### 1.1 为什么选择意图模型？

在 Agent-to-Agent (A2A) 经济中，支付行为不再只是"转一笔钱"这么简单。一个 AI Agent 可能需要：

- 按次调用某个 API 并即时付费（精确支付）
- 单次调用价格不确定的 API 并按实际用量付费（计量支付）
- 打开一条状态通道进行高频微支付（通道支付）
- 委托一项任务并在评估通过后释放资金（托管支付）
- 订阅一项周期性服务（订阅支付）

传统协议（如 x402 V1）将所有场景压缩为一个扁平的 `PaymentPayload`，导致字段含义模糊、
类型安全缺失、校验逻辑散落在各处。**意图模型 (Intent Model)** 的核心论点是：

> **将"业务意图"提升为协议一等公民 (first-class protocol object)。**

每种意图是一个带标签的联合类型 (tagged union)，拥有独立且完整的字段集合。这意味着：

1. **编译时类型安全** — TypeScript / Rust / Go 等语言可以在编译阶段捕获非法字段组合。
2. **自描述性** — 协议消息本身就能告诉你"这是什么业务"，无需查文档猜字段含义。
3. **独立演进** — 新增意图类型不会污染已有意图的字段空间。
4. **法律/财务映射** — 每种意图对应一类清晰的商业合同模式，便于合规审计。

### 1.2 与 x402 V2 和 MPP 的关系

本协议从 x402 V2 和 MPP (Micropayments Protocol) 中吸收了以下设计：

| 来源       | 保留的设计                                                      | 改进点                                                              |
|------------|----------------------------------------------------------------|---------------------------------------------------------------------|
| x402 V2    | HTTP 402 触发流程、EIP-3009 / Permit2 凭证体系、Facilitator 角色 | 将扁平 payload 重构为 tagged union intent；增加退款原语               |
| MPP        | 计量支付 (metered) 概念、状态通道微支付思路                        | 统一 meter 语义到 MeteredIntent；增加 ceiling 上限                    |
| 通用改进   | —                                                              | 增加 EscrowIntent / SubscriptionIntent；transport-agnostic 设计      |

### 1.3 目标场景

1. **HTTP 服务货币化** — Web API 在返回 402 时附带 PaymentOffer，客户端自动完成支付。
2. **Agent-to-Agent 支付** — AI Agent 通过 MCP 工具调用或 IM 消息交换 PaymentOffer / Mandate。
3. **按用量计费** — LLM token 计费、图片生成等单次调用价格不确定的场景。
4. **任务委托与托管** — Agent A 委托 Agent B 完成一项工作，评估通过后释放全部资金。
5. **周期性订阅** — SaaS 服务、数据源订阅等周期扣款场景。

---
## 2. 协议架构

### 2.1 数据流概览

```
                      PaymentOffer
  ┌──────────┐  ──────────────────────>  ┌──────────┐
  │          │                           │          │
  │  Seller  │                           │  Buyer   │
  │ (收款方) │  <──────────────────────  │ (付款方) │
  └────┬─────┘      PaymentReceipt       └────┬─────┘
       │                                      │
       │                                       │
       │    PaymentMandate + PaymentOffer      │
       │  <────────────────────────────────    │
       │  (Buyer 回传 Offer + Mandate)        │
       │                                       │
       │  ── forward (Offer + Mandate) ──>     │
       │                                       │
  ┌────▼─────────────────────────────────┐     │
  │            Facilitator               │     │
  │          (促成方/中继)               │     │
  │                                      │ ◄───┘
  │  1. 验证 offerHash 匹配              │  PaymentMandate
  │  2. 提交链上交易 / 通道操作           │
  │  3. 返回 PaymentReceipt              │
  └──────────────────────────────────────┘
```

**Seller 无状态设计**：Seller 在收到首次请求时生成 Offer 并返回 402。Seller 不缓存 Offer。
当 Buyer 携带 Mandate + Offer 回传时，Seller 直接将两者转发给 Facilitator，无需查找本地状态。

### 2.2 完整消息流（含退款路径）

```
  Buyer                    Seller                  Facilitator              Contract
    │                        │                         │                       │
    │── GET /resource ──────►│                         │                       │
    │                        │                         │                       │
    │◄── 402 + PaymentOffer ─│                         │                       │
    │    (Seller 生成 Offer)  │                         │                       │
    │                        │                         │                       │
    │  [Buyer 签署 Mandate]  │                         │                       │
    │                        │                         │                       │
    │── Offer + Mandate ────►│                         │                       │
    │  (Buyer 回传原始 Offer  │                         │                       │
    │   + 签署的 Mandate)     │                         │                       │
    │                        │── forward ─────────────►│                       │
    │                        │  (Offer + Mandate)      │                       │
    │                        │                         │── verify offerHash    │
    │                        │                         │── submit tx ─────────►│
    │                        │                         │◄── confirmed ─────────│
    │                        │◄── PaymentReceipt ──────│                       │
    │◄── 200 + data ────────│  + accessToken           │                       │
    │    + Receipt           │                         │                       │
    │                        │                         │                       │
    │         ... 正常访问期间 (X-APP-Access) ...       │                       │
    │                        │                         │                       │
    │                        │── PaymentRefund ───────►│  (Seller 发起退款)     │
    │                        │                         │── execute refund ─────►│
    │                        │                         │◄── confirmed ─────────│
    │                        │◄── RefundReceipt ──────│                       │
    │◄── RefundReceipt ─────│                         │                       │
    │                        │                         │                       │
```

**关键路径说明**：

1. **Buyer → Seller → Facilitator**：Buyer 不直接与 Facilitator 通信。Buyer 将 Offer + Mandate 发给 Seller，Seller 转发给 Facilitator。
2. **Seller 无状态**：Seller 不缓存 Offer，Buyer 回传时附带原始 Offer。
3. **offerHash 绑定**：Facilitator 验证 `keccak256(canonical(offer)) == mandate.offerRef.offerHash`，确保 Offer 未被篡改。

### 2.3 角色定义

| 角色           | 英文名       | 职责                                                                    |
|----------------|-------------|-------------------------------------------------------------------------|
| 付款方         | Buyer       | 持有资金、签署凭证 (credential)、发起 Mandate                           |
| 收款方         | Seller      | 提供服务/资源、生成 PaymentOffer、验证 AccessProof、可发起退款          |
| 促成方         | Facilitator | 中继/执行支付操作：提交链上交易、管理通道状态、缓存凭证、生成 Receipt    |

**Facilitator 可选性**：对于简单的 EIP-3009 直接转账场景，Buyer 可以自行提交链上交易，
此时 Facilitator 角色由 Buyer 自身兼任。但在 Permit2-batch、通道支付、托管支付中，
独立的 Facilitator 是必需的。

### 2.4 传输无关设计 (Transport-Agnostic)

协议消息 (PaymentOffer / PaymentMandate / PaymentReceipt / AccessProof / PaymentRefund / RefundReceipt) 
是纯 JSON 对象，不绑定任何特定传输层。

| 传输方式              | Offer 传递                     | Mandate 传递                    | Receipt 传递                   |
|-----------------------|-------------------------------|---------------------------------|-------------------------------|
| HTTP 402 流程         | 响应体 / `X-APP-Offer` 头     | `X-APP-Mandate` + `X-APP-Offer` 请求头 | `X-APP-Receipt` 响应头  |
| IM 消息 (Lark/飞书)  | JSON 消息卡片                  | JSON 消息卡片                   | JSON 消息卡片                 |
| MCP Tool Call         | Tool 返回值                    | Tool 参数                       | Tool 返回值                   |
| WebSocket             | JSON frame                    | JSON frame                      | JSON frame                    |

**HTTP Header 说明**：

| Header              | 方向            | 说明                                                                   |
|---------------------|----------------|------------------------------------------------------------------------|
| `X-APP-Offer`       | Buyer → Seller | Buyer 回传 Seller 原始 Offer (base64)。Seller 不缓存 Offer，直接从 Buyer 回传中获取并转发给 Facilitator。Facilitator 验证 `keccak256(canonical(offer)) == mandate.offerRef.offerHash`。 |
| `X-APP-Mandate`     | Buyer → Seller | Buyer 签署的支付授权 (base64)                                            |
| `X-APP-Receipt`     | Seller → Buyer | Facilitator 生成的支付收据 (base64)                                      |
| `X-APP-Access`      | Buyer → Seller | 支付成功后的访问令牌，用于后续资源请求                                    |

---
## 3. 核心数据结构

### 3.0 基础类型定义

以下基础类型贯穿整个协议：

```typescript
/**
 * 链引用 — 遵循 CAIP-2 格式
 * 例: "eip155:1" (以太坊主网), "eip155:137" (Polygon), "eip155:42161" (Arbitrum)
 */
type ChainRef = string;

/**
 * 资产引用 — 合约地址 (0x...)
 * 链已由顶层 network: ChainRef 确定,此处无需重复
 * native 资产使用约定地址 (如 0xEEEE...)
 */
type AssetRef = string;

/**
 * 参与方引用 — 链上地址 (0x...)
 * 链已由顶层 network: ChainRef 确定,此处无需重复
 */
type PartyRef = string;

/**
 * 促成方引用 — 包含端点和可选的公钥
 */
interface FacilitatorRef {
  /** 促成方的链上地址 */
  address: PartyRef;
  /** 促成方的 API 端点 */
  endpoint: string;
  /** 促成方的公钥 (用于加密 Mandate)，hex 编码 */
  publicKey?: string;
  /** 促成方支持的凭证类型列表 */
  supportedCredentials?: CredentialKind[];
}

/**
 * 资源描述 — 标识被付费保护的资源
 */
interface ResourceDesc {
  /** 资源 URL */
  url: string;
  /** 资源的 HTTP 方法 (仅 HTTP 传输时有意义) */
  method?: string;
  /** 资源的人类可读描述 */
  description?: string;
  /** 资源的 MIME 类型 */
  contentType?: string;
}

/**
 * 凭证种类枚举
 */
type CredentialKind =
  | 'eip3009'
  | 'permit2'
  | 'permit2-batch'
  | 'channel-voucher'
  | 'siwx'
  | 'card-token';

/**
 * ISO 8601 时间戳字符串
 */
type Timestamp = string;

/**
 * 十进制字符串表示的金额 (避免浮点精度问题)
 * 例: "1000000" 表示 1 USDC (6 位精度)
 */
type Amount = string;

/**
 * 十六进制编码的字节串, 带 0x 前缀
 */
type HexString = string;

/**
 * UUID v4 字符串
 */
type UUID = string;

/**
 * EIP-712 域定义
 */
interface EIP712Domain {
  name: string;
  version: string;
  chainId: number;
  verifyingContract: string;
  salt?: HexString;
}
```

### 3.1 PaymentOffer (Seller → Buyer)

PaymentOffer 是协议的起始消息，由收款方 (Seller) 生成并发送给付款方 (Buyer)。
它完整描述了"需要支付什么、支付给谁、用什么方式支付"。

```typescript
interface PaymentOffer {
  /** 协议标识与版本 */
  protocol: 'app/1';

  /** 此 Offer 的唯一标识 (UUID v4) */
  offerId: UUID;

  /** 目标链 (CAIP-2) */
  network: ChainRef;

  /** 支付资产 */
  asset: AssetRef;

  /** 收款方地址 */
  payee: PartyRef;

  /** 支付意图 — 标签联合类型，描述具体的业务语义 */
  intent: PaymentIntent;

  /**
   * Offer 模式:
   * - 'instant': 一次性报价，支付后即失效
   * - 'persistent': 持久报价，可被多次使用 (如 API 定价页)
   */
  mode: 'instant' | 'persistent';

  /** 访问控制规格 — 支付成功后如何获取资源访问权 */
  access?: AccessSpec;

  /** 推荐/指定的促成方 */
  facilitator?: FacilitatorRef;

  /** Offer 的有效截止时间 (ISO 8601)，过期后不应被接受 */
  validBefore: Timestamp;

  /** 被保护的资源描述 */
  resource?: ResourceDesc;

  /** 签名提示 — 告知 Buyer 使用何种凭证签名方式 */
  signingHint: SigningHint;

  /** Seller 对此 Offer 的签名 (可选，用于防篡改) */
  signature?: HexString;
}
```

#### AccessSpec 定义

```typescript
interface AccessSpec {
  /** 访问证明类型 */
  kind: 'subscription-token' | 'channel-token' | 'siwx-session';

  /**
   * 访问有效期 (秒)
   * 仅对 siwx-session 有意义
   */
  ttlSec?: number;

  /**
   * 访问范围描述
   */
  scope?: string[];

  /**
   * 是否支持续期
   */
  renewable?: boolean;
}
```

### 3.2 PaymentIntent — 五种意图 (Tagged Union)

PaymentIntent 是协议的核心创新，它将不同的支付业务语义编码为带标签的联合类型。
每种意图拥有独立的、完整的字段集合，不存在跨意图的字段污染。

```typescript
type PaymentIntent =
  | ExactIntent
  | MeteredIntent
  | ChannelIntent
  | EscrowIntent
  | SubscriptionIntent;
```

#### 3.2.1 ExactIntent — 精确支付

最简单的意图：支付一个精确的金额。适用于单次 API 调用、文件下载、一次性服务等场景。

```typescript
interface ExactIntent {
  /** 意图标签 */
  kind: 'exact';

  /** 精确支付金额 (最小单位的十进制字符串) */
  amount: Amount;

  /** 支付备注/描述 (人类可读) */
  memo?: string;
}
```

#### 3.2.2 MeteredIntent — 计量支付

按用量计费的意图。适用于 LLM token 计费、API 调用次数计费、数据传输量计费等场景。
MeteredIntent 描述的是**单次 HTTP 请求**，价格在请求前不确定。
Buyer 授权一个上限额度 (ceiling)，Seller 执行后报告实际用量 (actualAmount)，
Facilitator 扣取 min(actualAmount, ceiling)。

流程：单次请求 → Seller 执行 → Seller 报告 actualAmount → Facilitator 扣取 min(actual, ceiling) → 完成。

```typescript
interface MeteredIntent {
  /** 意图标签 */
  kind: 'metered';

  /** 单次调用最大扣款上限 (atomic units) */
  ceiling: Amount;

  /** 计量信息 */
  meter: MeterDef;

  /** 支付备注 */
  memo?: string;
}

interface MeterDef {
  /** 计量单位名称, 例: "token", "request", "byte", "second" */
  unit: string;

  /** 每单位价格 (最小单位的十进制字符串) */
  unitPrice: Amount;

  /** 计量精度 — 最小计量粒度, 默认 1 */
  precision?: number;

  /** 计量单位的人类可读描述 */
  description?: string;
}
```

#### 3.2.3 ChannelIntent — 通道支付

基于状态通道的高频微支付意图。适用于实时数据流、游戏内交易、持续性计算资源消耗等场景。
Buyer 在链上锁定一笔保证金 (deposit)，后续通过链下签名凭证 (voucher) 逐步释放。

```typescript
interface ChannelIntent {
  /** 意图标签 */
  kind: 'channel';

  /** 状态通道合约地址 */
  contract: PartyRef;

  /** 初始保证金金额 */
  deposit: Amount;

  /** 单次 voucher 的最小增量金额 — 防止过于频繁的微小增量 */
  minVoucherDelta: Amount;

  /** 可选的计量器 — 将 voucher 增量与用量单位关联 */
  meter?: MeterDef;

  /** 通道生命周期 (秒) — 到期后自动进入关闭流程 */
  lifetime: number;

  /** 通道争议期 (秒) — 关闭时的链上挑战窗口 */
  disputePeriod?: number;

  /** 是否允许单方面追加保证金 */
  topUpAllowed?: boolean;

  /** 支付备注 */
  memo?: string;
}
```

#### 3.2.4 EscrowIntent — 托管支付

资金托管意图，适用于任务委托、争议仲裁等场景。
Buyer 将全额资金锁定到托管合约中，Seller 完成交付后由评估者 (evaluator) 判定通过/失败：
通过则全额释放给 Seller，失败则全额退还给 Buyer。

```typescript
interface EscrowIntent {
  /** 意图标签 */
  kind: 'escrow';

  /** 托管总金额 */
  amount: Amount;

  /** 托管合约地址 */
  contract: PartyRef;

  /** 评估者/仲裁者地址 — 有权判定交付通过或失败 */
  evaluator: PartyRef;

  /** 时间线约束 */
  timeline: {
    /** 总截止时间 (Unix 时间戳) — 超过此时间未完成则自动退还 Buyer */
    deadline: number;

    /** 争议窗口期 (秒) — Seller 声明完成后，Buyer 可在此窗口内发起争议 */
    disputeWindowSec: number;
  };

  /** 外部参考标识 (如任务 ID、合同编号等) */
  externalRef?: string;

  /** 回调钩子 — 用于通知托管状态变更 */
  hook?: {
    /** 回调 URL */
    url: string;

    /** 回调时附带的认证头 */
    authHeader?: string;

    /** 关注的事件类型 */
    events: ('escrow-completed' | 'escrow-disputed' | 'escrow-released' | 'escrow-refunded')[];
  };

  /** 托管盐值 — 用于确定性生成托管合约地址 (CREATE2) */
  salt?: HexString;

  /** 支付备注 */
  memo?: string;
}
```

#### 3.2.5 SubscriptionIntent — 订阅支付

周期性扣款意图，适用于 SaaS 订阅、数据源订阅、API 配额订阅等场景。
支持首期预付 (initialCharge) 和退款策略 (refundPolicy)。

```typescript
interface SubscriptionIntent {
  /** 意图标签 */
  kind: 'subscription';

  /** 每期支付金额 */
  amountPerPeriod: Amount;

  /**
   * 金额模式:
   * - 'fixed': 每期固定金额
   * - 'max': amountPerPeriod 为每期上限，实际金额由 Seller 决定
   */
  amountMode: 'fixed' | 'max';

  /** 订阅周期长度 (秒), 例: 2592000 = 30 天 */
  periodSec: number;

  /** 最大周期数 — 达到后自动终止, 0 表示无限 */
  maxPeriods: number;

  /** 订阅开始时间 (ISO 8601) */
  startAt: Timestamp;

  /** 订阅合约地址 — 管理订阅状态的链上合约 */
  contract: PartyRef;

  /** 是否包含计量组件 — 允许在固定订阅费基础上追加用量费 */
  metered?: {
    /** 计量器定义 */
    meter: MeterDef;

    /** 计量上限金额 (每期) */
    ceilingPerPeriod: Amount;
  };

  /** 订阅计划元数据 — 人类可读的计划信息 */
  plan?: SubscriptionPlan;

  /**
   * 首期预付配置 — 支持一次性收取多个周期的费用
   * 适用于"年付优惠"等场景
   */
  initialCharge?: InitialCharge;

  /**
   * 退款策略:
   * - 'no_prorate': 不支持按比例退款，退订后服务持续到当前周期结束
   * - 'pro_rated': 支持按比例退款，退订后按剩余天数退款
   */
  refundPolicy: 'no_prorate' | 'pro_rated';

  /** 支付备注 */
  memo?: string;
}

interface InitialCharge {
  /** 预付周期数 */
  periodCount: number;

  /** 预付总金额 (可能包含折扣，因此不一定等于 amountPerPeriod * periodCount) */
  totalAmount: Amount;

  /** 此预付是否覆盖前 N 个周期 (始终为 true) */
  coversFirstPeriods: true;
}

interface SubscriptionPlan {
  /** 计划 ID */
  planId: string;

  /** 计划名称 */
  name: string;

  /** 计划描述 */
  description?: string;

  /** 计划等级 (用于升降级判断) */
  tier?: number;

  /** 功能列表 */
  features?: string[];
}
```

### 3.3 SigningHint

SigningHint 告知 Buyer 应该使用哪种凭证机制来签署支付授权。
不同的凭证类型对应不同的结算通道：链上合约（ERC-20）或卡网络（Mastercard/Visa）。

```typescript
interface SigningHint {
  /** 推荐的凭证类型列表 (按优先级排序) */
  credentialTypes: CredentialKind[];

  /** EIP-712 签名域定义 — 用于 eip3009 和 permit2 类凭证 */
  eip712Domain?: EIP712Domain;

  /** 通道合约的 EIP-712 域 — 用于 channel-voucher 凭证 */
  channelDomain?: EIP712Domain;

  /** SIWX 配置 — 用于 siwx 凭证 */
  siwxConfig?: SiwxConfig;

  /** Permit2 合约地址 (如果 credentialTypes 包含 permit2 / permit2-batch) */
  permit2Address?: PartyRef;

  /** 卡支付配置 — 用于 card-token 凭证 */
  cardPayment?: CardPaymentConfig;
}

interface SiwxConfig {
  /** SIWX 域名 */
  domain: string;

  /** SIWX 版本 */
  version: string;

  /** 链 ID */
  chainId: string;

  /** 声明的 URI */
  uri: string;

  /** nonce 获取端点 */
  nonceEndpoint?: string;
}

interface CardPaymentConfig {
  /** 支持的卡网络 */
  supportedNetworks: ('mastercard' | 'visa' | 'amex')[];

  /** 绑卡 + 3DS 认证页面 URL (Buyer 首次绑卡时访问) */
  enrollmentUrl: string;

  /** 支持的货币 (ISO 4217) */
  currencies: string[];
}
```

**链上支付与卡支付共存**：

Seller 可以同时声明支持链上和卡网络两种支付方式，Buyer 自行选择：

```json
{
  "credentialTypes": ["eip3009", "permit2", "card-token"],
  "eip712Domain": { "name": "A2APay", "version": "1", "chainId": 196, ... },
  "cardPayment": {
    "supportedNetworks": ["mastercard", "visa"],
    "enrollmentUrl": "https://pay.facilitator.com/enroll",
    "currencies": ["USD", "EUR"]
  }
}
```

### 3.4 PaymentMandate (Buyer → Facilitator)

PaymentMandate 是 Buyer 对 PaymentOffer 的响应。它包含 Buyer 签署的支付凭证。
Mandate 是"我同意按这个 Offer 付款，这是我的签名授权"。

**重要：Buyer 回传 Offer 机制**

Buyer 在发送 Mandate 的同时，**必须**将原始 PaymentOffer 一并回传 (通过 `X-APP-Offer` Header 或消息体)。
这使得 Seller 无需缓存 Offer 即可保持无状态：

1. Seller 生成 Offer → 返回 402 给 Buyer → **不缓存 Offer**
2. Buyer 收到 Offer → 签署 Mandate → 将 Offer + Mandate 一起发回 Seller
3. Seller 收到 (Offer, Mandate) 对 → 直接转发给 Facilitator
4. Facilitator 验证 `keccak256(canonical(offer)) == mandate.offerRef.offerHash`
5. offerHash 绑定确保 Buyer 无法篡改 Offer 内容

```typescript
interface PaymentMandate {
  /** 协议标识 */
  protocol: 'app/1';

  /** 对应的 Offer 引用 — offerId 是唯一业务关联键 */
  offerRef: OfferRef;

  /** 付款方地址 */
  payer: PartyRef;

  /** 支付凭证 — 带标签的联合类型，包含链上签名授权 */
  credential: PaymentCredential;

  /** Mandate 签署时间 (ISO 8601) */
  signedAt: Timestamp;

  /** Buyer 对整个 Mandate 的签名 (包括 offerHash 绑定) */
  mandateSignature?: HexString;
}

interface OfferRef {
  /** 对应的 Offer ID */
  offerId: UUID;

  /** Offer 内容的哈希 (keccak256)，用于防止 Offer 被篡改 */
  offerHash: HexString;
}
```

#### PaymentCredential — 六种凭证类型

```typescript
type PaymentCredential =
  | EIP3009Cred
  | Permit2Cred
  | Permit2BatchCred
  | ChannelVoucherCred
  | SiwxCred
  | CardTokenCred;
```

##### EIP3009Cred — 基于 EIP-3009 (transferWithAuthorization) 的凭证

适用于 ExactIntent，一次性精确转账。

```typescript
interface EIP3009Cred {
  /** 凭证标签 */
  kind: 'eip3009';

  /** 转账发送方 (等于 payer 的链上地址) */
  from: HexString;

  /** 转账接收方 (等于 payee 的链上地址) */
  to: HexString;

  /** 转账金额 (uint256) */
  value: Amount;

  /** 授权生效时间 (unix timestamp) */
  validAfter: number;

  /** 授权失效时间 (unix timestamp) */
  validBefore: number;

  /** 防重放 nonce (bytes32) */
  nonce: HexString;

  /** EIP-712 签名 v */
  v: number;

  /** EIP-712 签名 r */
  r: HexString;

  /** EIP-712 签名 s */
  s: HexString;
}
```

##### Permit2Cred — 基于 Uniswap Permit2 (PermitTransferFrom) 的凭证

适用于 ExactIntent 和 MeteredIntent，支持灵活的授权额度。

```typescript
interface Permit2Cred {
  /** 凭证标签 */
  kind: 'permit2';

  /** Permit2 合约地址 */
  permit2Address: HexString;

  /** PermitTransferFrom 结构 */
  permitted: {
    /** 代币合约地址 */
    token: HexString;

    /** 授权金额 (uint256) — 对于 metered 意图，等于 ceiling */
    amount: Amount;
  };

  /** spender 地址 (通常是 Facilitator) */
  spender: HexString;

  /** nonce (uint256) */
  nonce: Amount;

  /** 过期时间 (unix timestamp) */
  deadline: number;

  /** EIP-712 签名 */
  signature: HexString;
}
```

##### Permit2BatchCred — 基于 Permit2 批量授权的凭证

适用于 SubscriptionIntent，允许一次签名授权多期扣款。
关键设计：通过 termsBinding 将订阅条款哈希绑定到签名中，防止条款篡改。

```typescript
interface Permit2BatchCred {
  /** 凭证标签 */
  kind: 'permit2-batch';

  /** Permit2 合约地址 */
  permit2Address: HexString;

  /** 批量授权列表 */
  permitted: {
    token: HexString;
    amount: Amount;
  }[];

  /** spender 地址 */
  spender: HexString;

  /** nonce (uint256) */
  nonce: Amount;

  /** 过期时间 (unix timestamp) */
  deadline: number;

  /**
   * 订阅条款绑定 — 将业务条款哈希编码到 Permit2 witness 中
   * 防止 Facilitator 在不同条款下复用此签名
   */
  termsBinding: SubscriptionTermsBinding;

  /** EIP-712 签名 (含 witness) */
  signature: HexString;
}

interface SubscriptionTermsBinding {
  /** 订阅条款哈希 (keccak256 of SubscriptionIntent canonical JSON) */
  termsHash: HexString;

  /** 绑定的 Offer ID */
  offerId: UUID;

  /** 授权的最大期数 */
  maxPeriods: number;

  /** 每期最大金额 */
  maxAmountPerPeriod: Amount;

  /** 订阅开始时间 (unix timestamp) */
  startTimestamp: number;

  /** 周期长度 (秒) */
  periodSec: number;
}
```

##### ChannelVoucherCred — 状态通道凭证

适用于 ChannelIntent，包含通道内的累计支付凭证。

```typescript
interface ChannelVoucherCred {
  /** 凭证标签 */
  kind: 'channel-voucher';

  /** 通道 ID (由合约生成) */
  channelId: HexString;

  /** 累计支付金额 — 每次更新递增 */
  cumulativeAmount: Amount;

  /** 凭证序号 — 单调递增，用于防重放和确定最新状态 */
  seq: number;

  /** EIP-712 签名 */
  signature: HexString;
}
```

##### SiwxCred — Sign-In with X 凭证

适用于不涉及链上转账的身份验证场景，如免费额度解锁、白名单验证等。
可与其他凭证组合使用。

```typescript
interface SiwxCred {
  /** 凭证标签 */
  kind: 'siwx';

  /** SIWX 消息原文 */
  message: string;

  /** 签名 */
  signature: HexString;

  /** 签名者地址 */
  signer: HexString;

  /** nonce */
  nonce: string;

  /** 签名时间 (ISO 8601) */
  issuedAt: Timestamp;

  /** 过期时间 (ISO 8601) */
  expiresAt: Timestamp;
}
```

##### CardTokenCred — 卡网络代币化凭证

适用于 Mastercard / Visa 等传统卡网络支付。Buyer 首次通过 3DS 认证绑卡后，
Facilitator 获得网络代币（MDES/VTS），后续 Agent 使用代币发起 MIT（商户发起交易），
无需人工干预。

```typescript
interface CardTokenCred {
  /** 凭证标签 */
  kind: 'card-token';

  /** 卡网络代币 (由 Mastercard MDES / Visa VTS 生成，非真实卡号) */
  token: string;

  /** MIT 协议 ID (首次 3DS 认证时与发卡行建立的扣款协议) */
  agreementId: string;

  /** 卡网络 */
  cardNetwork: 'mastercard' | 'visa' | 'amex';

  /** 代币类型: gateway = 网关级代币, network = 网络级代币 (MDES/VTS) */
  tokenType: 'gateway' | 'network';

  /** 到期月 (MM) */
  expiryMonth: string;

  /** 到期年 (YYYY) */
  expiryYear: string;
}
```

**关键概念：**

- **Token**：不是真实卡号，而是 Mastercard MDES 或 Visa VTS 生成的网络级代币，PCI DSS 合规
- **AgreementId**：首次 3DS 认证时建立的 MIT 协议，允许后续无人参与的商户发起交易
- **MIT (Merchant Initiated Transaction)**：Agent/Facilitator 作为商户角色发起扣款，无需 3DS 挑战

**绑卡流程（一次性，需要 User 参与）：**

```
1. User 访问 Facilitator 提供的 enrollmentUrl
2. 在安全环境中输入卡号
3. 3DS 认证 (INITIATE_AUTHENTICATION → AUTHENTICATE_PAYER)
4. 首次 VERIFY + TOKENIZE → 获得 token + agreementId
5. Facilitator 安全存储 token + agreementId (Buyer Agent 只保存引用 ID)
6. 后续 Agent 付费时：传 cardTokenRefId → Facilitator 用存储的 token 调卡网络
```

**注意：Buyer Agent 不直接持有 token**。token 存储在 Facilitator 端（PCI DSS 合规环境）。
Buyer Agent 持有的是一个 `cardTokenRefId`（Facilitator 内部的索引 ID），通过 Facilitator API 触发扣款。

因此实际 Mandate 中的 CardTokenCred 有两种使用形态：

- **Facilitator-hosted**（推荐）：Buyer 传 `cardTokenRefId`，Facilitator 内部查找 token 并调卡网络
- **Agent-held**（高级）：Buyer Agent 自己持有 token（需要 Agent 环境满足 PCI DSS）

### 3.5 PaymentReceipt

PaymentReceipt 由 Facilitator 生成，确认支付操作的结果。

```typescript
interface PaymentReceipt {
  /** 协议标识 */
  protocol: 'app/1';

  /** 关联的 Offer ID — offerId 是唯一业务关联键 (替代 receiptId/mandateRef) */
  offerId: UUID;

  /**
   * 支付状态:
   * - 'success': 支付成功
   * - 'pending': 交易已提交但未确认
   * - 'failed': 支付失败
   */
  status: 'success' | 'pending' | 'failed';

  /** 实际支付金额 */
  settledAmount?: Amount;

  /** 链上交易信息 (链上支付时填) */
  onchain?: OnchainInfo;

  /** 卡网络结算信息 (卡支付时填) */
  cardSettlement?: CardSettlementInfo;

  /** 访问令牌 — 支付成功后返回的资源访问凭据 */
  accessToken?: AccessTokenInfo;

  /** 失败信息 (当 status 为 failed 时) */
  failure?: FailureInfo;

  /** 退款索引 — 列出此 Receipt 关联的所有退款记录 */
  refunds?: RefundIndex[];

  /** Facilitator 对此 Receipt 的签名 */
  signature: HexString;

  /** Receipt 生成时间 (ISO 8601) */
  issuedAt: Timestamp;
}

interface AccessTokenInfo {
  /** 访问令牌 ID — Buyer 用此 ID 构造 AccessProof */
  id: string;
  /** 令牌类型 */
  kind: 'subscription-id' | 'channel-id' | 'session-id';
  /** 过期时间 */
  expiresAt?: Timestamp;
}

interface OnchainInfo {
  /** 链上交易哈希 */
  txHash: HexString;
  /** 区块号 */
  blockNumber: number;
  /** 确认数 */
  confirmations: number;
}

interface FailureInfo {
  /** 错误码 */
  code: string;
  /** 人类可读的错误描述 */
  message: string;
}

interface RefundIndex {
  /** 退款 ID */
  refundId: string;
  /** 退款金额 */
  amount: Amount;
  /** 退款时间 */
  refundedAt: Timestamp;
}
```

#### CardSettlementInfo — 卡网络结算信息

```typescript
interface CardSettlementInfo {
  /** 卡网络 */
  cardNetwork: 'mastercard' | 'visa' | 'amex';

  /** 授权码 (卡网络返回) */
  authorizationCode: string;

  /** 卡号后 4 位 (脱敏) */
  last4: string;

  /** 响应码 ("00" = 批准) */
  responseCode: string;

  /** 结算金额 (法币 atomic units，如美分) */
  settledAmount: string;

  /** 结算货币 (ISO 4217) */
  currency: string;

  /** 交易参考号 (用于退款和对账) */
  transactionRef: string;
}
```

#### 设计要点

- `termsBinding` 是关键安全特性：订阅条款哈希被编码进 Permit2 签名中，
  Facilitator 无法用同一签名在不同条款下扣款。
- `initialCharge` 支持年付预收，`coversFirstPeriods: true` 明确表示预付覆盖前 12 期。
- `refundPolicy: 'pro_rated'` 允许用户中途退订并获得按比例退款。
- `amountMode: 'fixed'` 表示每期金额固定；如果设为 `'max'`，Seller 可以在上限内灵活定价。

---

## 4. AccessProof — 访问证明

支付成功后，Buyer 需要向 Seller 证明自己已付费，才能访问受保护的资源。
AccessProof 是 Buyer 构造的访问凭据，通过 `X-APP-Access` Header 附带在每次资源请求中。

**关键设计：Buyer 构造，Seller 验证**

- Facilitator 在 PaymentReceipt 中返回 `accessToken`（包含 id 和 kind）
- Buyer 使用 `accessToken.id` + 钱包签名构造 AccessProof
- Seller 验证 AccessProof 的合法性，决定是否放行

### 4.1 AccessProof 接口定义

```typescript
interface AccessProof {
  kind: 'subscription-id' | 'channel-id' | 'siwx';
  offerId: string;
  proof: SubscriptionProof | ChannelProof | SiwxProof;
}

interface SubscriptionProof {
  kind: 'subscription-id';
  subId: string;
  payer: string;
  timestamp: number;
  signature: string;
}

interface ChannelProof {
  kind: 'channel-id';
  channelId: string;
  seq: number;
  cumulativeAmount: string;
  signature: string;
}

interface SiwxProof {
  kind: 'siwx';
  message: string;
  signature: string;
}
```

### 4.2 三种 AccessProof 类型对比

| kind | Buyer 构造方式 | Seller 验证方式 | 适用 Intent |
|---|---|---|---|
| `subscription-id` | `subId` + 钱包签名 | 查链上订阅状态 | subscription |
| `channel-id` | voucher + 签名 | 验签 + 比较 seq | channel |
| `siwx` | CAIP-122 消息 + 签名 | 验签 + 查本地 `hasPaid()` | exact, metered, escrow |

### 4.3 构造与验证流程

```
  Buyer                          Seller                    链上合约
    │                              │                          │
    │  [收到 Receipt.accessToken]  │                          │
    │  [构造 AccessProof]          │                          │
    │                              │                          │
    │── GET /resource ────────────►│                          │
    │   X-APP-Access: base64(      │                          │
    │     AccessProof JSON)        │                          │
    │                              │── verify proof ──────────►│  (subscription-id: 查链)
    │                              │◄── valid ────────────────│
    │◄── 200 + data ──────────────│                          │
    │                              │                          │
```

### 4.4 各类型详细说明

#### subscription-id

Buyer 持有链上订阅 ID（由 Facilitator 在 `Receipt.accessToken.id` 中返回）。
每次请求时，Buyer 用钱包签名 `subId + timestamp`，Seller 查链上订阅合约验证：
1. 该 `subId` 对应的订阅仍处于 active 状态
2. 签名者 (`payer`) 是该订阅的付款方
3. 当前时间在订阅有效期内

#### channel-id

Buyer 在每次请求时附带最新的 channel voucher 作为访问证明。
Seller 验证：
1. `channelId` 对应的通道仍然 open
2. voucher 签名有效（EIP-712）
3. `seq` ≥ 上一次见到的 seq（防回放）
4. `cumulativeAmount` 覆盖了当前请求的费用

#### siwx (Sign-In with X)

适用于 exact / metered / escrow 等一次性支付场景。
Buyer 使用 CAIP-122 格式的消息 + 钱包签名构造 proof。
Seller 验证：
1. 签名有效
2. 签名者地址在本地 `hasPaid(address, offerId)` 查询中返回 true
3. 消息中的 nonce 未被使用过
4. 消息未过期

### 4.5 Header 格式

```
X-APP-Access: base64url(JSON.stringify(accessProof))
```

示例：

```json
{
  "kind": "siwx",
  "offerId": "f7e6d5c4-b3a2-4190-8876-543210abcdef",
  "proof": {
    "kind": "siwx",
    "message": "pay.example.com wants you to sign in...\nNonce: abc123",
    "signature": "0x1234..."
  }
}
```

---

## 5. 退款协议

本节定义 APP/1 的退款原语。退款是协议级特性——在 Agent-to-Agent 场景中，
两个 AI Agent 之间没有"客服电话"，因此退款必须结构化、可验证、可审计。

### 5.1 RefundCredential — 退款凭证类型

RefundCredential 是退款操作使用的凭证，与 PaymentCredential 对应。
每种退款凭证对应一种退款结算通道。

```typescript
type RefundCredential =
  | Permit2RefundCred
  | EIP3009RefundCred
  | CardRefundCred;
```

##### CardRefundCred — 卡网络退款凭证

适用于通过卡网络（Mastercard / Visa）完成的原路退款。Facilitator 使用原交易参考号
向卡网络发起退款请求。

```typescript
interface CardRefundCred {
  /** 凭证标签 */
  kind: 'card-refund';

  /** 原交易参考号 (from CardSettlementInfo.transactionRef) */
  originalTransactionRef: string;

  /** 退款金额 */
  refundAmount: string;

  /** 退款货币 (ISO 4217) */
  currency: string;

  /** 卡网络 */
  cardNetwork: 'mastercard' | 'visa' | 'amex';
}
```

**设计要点：**

- `originalTransactionRef` 与原 PaymentReceipt 中 `cardSettlement.transactionRef` 一致，确保退款关联到正确的原始交易
- 退款金额可以 ≤ 原交易金额（支持部分退款）
- Facilitator 通过 MPGS Refund API 提交退款，卡网络原路返还至持卡人

##### EIP3009RefundCred — 基于 EIP-3009 的退款凭证

适用于链上 ERC-20 退款。Seller 签署 `transferWithAuthorization`，将资金从 Seller 钱包退还给 Buyer。

```typescript
interface EIP3009RefundCred {
  /** 凭证标签 */
  kind: 'eip3009-refund';

  /** 转账发送方 (Seller 的链上地址) */
  from: HexString;

  /** 转账接收方 (原 Buyer 的链上地址) */
  to: HexString;

  /** 退款金额 (uint256) */
  value: Amount;

  /** 授权生效时间 (unix timestamp) */
  validAfter: number;

  /** 授权失效时间 (unix timestamp) */
  validBefore: number;

  /** 防重放 nonce (bytes32) */
  nonce: HexString;

  /** EIP-712 签名 v */
  v: number;

  /** EIP-712 签名 r */
  r: HexString;

  /** EIP-712 签名 s */
  s: HexString;
}
```

##### Permit2RefundCred — 基于 Permit2 的退款凭证

适用于 Seller 通过 Permit2 授权退款。常用于订阅退款场景。

```typescript
interface Permit2RefundCred {
  /** 凭证标签 */
  kind: 'permit2-refund';

  /** Permit2 合约地址 */
  permit2Address: HexString;

  /** 授权详情 */
  permitted: {
    /** 代币合约地址 */
    token: HexString;

    /** 退款金额 (uint256) */
    amount: Amount;
  };

  /** spender 地址 (通常是 Facilitator) */
  spender: HexString;

  /** nonce (uint256) */
  nonce: Amount;

  /** 过期时间 (unix timestamp) */
  deadline: number;

  /** EIP-712 签名 */
  signature: HexString;
}
```

### 5.2 PaymentRefund — Seller 主动退款

PaymentRefund 由 Seller 发起，描述退款请求的完整信息。
offerId 是退款与原始支付之间的唯一关联键。

```typescript
interface PaymentRefund {
  protocol: 'app/1';

  /** 关联的原始支付 (offerId 是唯一关联键) */
  offerId: string;

  /** 退款发起方 (通常是 Seller) */
  refunder: PartyRef;

  /** 退款接收方 (通常是原 Buyer) */
  refundTo: PartyRef;

  /** 退款意图 */
  intent: RefundIntent;

  /** 退款凭证 */
  credential: RefundCredential;

  /** 签名时间 */
  signedAt: number;

  /** 有效期 */
  validBefore: number;
}
```

#### RefundIntent — 四种退款意图 (Tagged Union)

```typescript
type RefundIntent =
  | { kind: 'full'; reason: RefundReason }
  | { kind: 'partial'; amount: string; reason: RefundReason }
  | { kind: 'prorated'; consumedRatio: number; computedAmount: string; reason: RefundReason }
  | { kind: 'compensation'; amount: string; allowOverpay: boolean; reason: RefundReason };

type RefundReason =
  | 'service_failure'
  | 'charge_error'
  | 'regulatory'
  | 'subscription_cancel'
  | 'escrow_rejected'
  | 'other';
```

**RefundIntent 说明：**

| kind           | 场景                                    | 特殊字段                                            |
|----------------|----------------------------------------|-----------------------------------------------------|
| `full`         | 全额退款 (服务故障、未使用等)            | 无额外字段                                           |
| `partial`      | 部分退款 (部分服务不可用)                | `amount`: 退款金额                                   |
| `prorated`     | 按比例退款 (订阅中途退订)                | `consumedRatio`: 已消耗比例; `computedAmount`: 计算后退款金额 |
| `compensation` | 补偿退款 (超出原付款金额的额外补偿)       | `amount`: 补偿金额; `allowOverpay`: 是否允许超过原支付金额   |

### 5.3 RefundReceipt — 退款收据

RefundReceipt 由 Facilitator 生成，确认退款操作的结果。

```typescript
interface RefundReceipt {
  protocol: 'app/1';

  /** 关联的原始支付 Offer ID */
  offerId: string;

  /** 退款状态 */
  status: 'success' | 'pending' | 'failed';

  /** 实际退款金额 */
  refundAmount: string;

  /** 链上退款信息 (链上退款时填) */
  onchain?: OnchainInfo;

  /** 卡网络退款结算信息 (卡退款时填) */
  cardSettlement?: CardSettlementInfo;

  /** 失败信息 */
  failure?: FailureInfo;

  /** 退款完成时间 */
  refundedAt: number;
}
```

### 5.4 跨意图退款矩阵

| Payment Intent         | 典型 RefundIntent           | 典型 RefundCredential              | 资金来源                    |
|------------------------|----------------------------|------------------------------------|----------------------------|
| exact                  | full / partial             | eip3009-refund / card-refund       | Seller 钱包 / 卡网络       |
| metered                | partial                    | eip3009-refund / card-refund       | Seller 钱包 / 卡网络       |
| channel (closed)       | partial                    | eip3009-refund                     | Seller 钱包               |
| escrow                 | full / partial             | escrow-release                     | 合约托管                   |
| subscription           | partial / prorated         | permit2-refund / card-refund       | Seller 钱包 / 卡网络       |

### 5.5 退款设计约束

- **不退 Facilitator fee (默认)** — 退款金额仅涉及 Seller 与 Buyer 之间的资金，Facilitator 手续费默认不参与退款。
- **累计退款不超过原扣款** — 对同一 offerId 的所有退款总额不得超过原始支付金额。`compensation` + `allowOverpay=true` 为唯一例外，用于 Seller 主动补偿场景。
- **Seller-initiated only (v1)** — 本版本仅支持 Seller 发起退款，不支持 Buyer 申请退款。后续版本可扩展 Buyer-initiated refund request。

---

---

## 6. 场景示例

本节通过具体场景展示五种意图的端到端流程 (§6.1–§6.5)，以及进阶场景 (§6.6–§6.8)。

### 6.1 ExactIntent — 精确支付场景

**场景**：Buyer Agent 调用一个天气 API，单次调用固定收费 $1 USDC。

```
  Buyer Agent              Seller (Weather API)        Facilitator           Polygon
    │                        │                           │                     │
    │── GET /weather?city= ─►│                           │                     │
    │   New York              │                           │                     │
    │                        │                           │                     │
    │◄── 402 + PaymentOffer ─│                           │                     │
    │    intent:              │                           │                     │
    │      kind: exact        │                           │                     │
    │      amount: "1000000"  │  (1 USDC, 6 decimals)    │                     │
    │    signingHint:         │                           │                     │
    │      [eip3009, permit2] │                           │                     │
    │                        │                           │                     │
    │  [签署 EIP-3009         │                           │                     │
    │   transferWithAuth]     │                           │                     │
    │                        │                           │                     │
    │── Offer + Mandate ────►│                           │                     │
    │   cred: eip3009         │── forward ──────────────►│                     │
    │                        │  (Offer + Mandate)        │── submit tx ───────►│
    │                        │                           │◄── confirmed ───────│
    │                        │◄── Receipt ──────────────│                     │
    │◄── 200 + weather data ─│  + accessToken            │                     │
    │                        │                           │                     │
```

### 6.2 MeteredIntent — 计量支付场景

**场景**：Buyer Agent 调用 LLM API，按 token 计费。单次请求价格不确定，Buyer 授权上限 $5。

```
  Buyer Agent              Seller (LLM API)            Facilitator           Polygon
    │                        │                           │                     │
    │── POST /llm/chat ─────►│                           │                     │
    │   {"prompt": "..."}    │                           │                     │
    │                        │                           │                     │
    │◄── 402 + PaymentOffer ─│                           │                     │
    │    intent:              │                           │                     │
    │      kind: metered      │                           │                     │
    │      ceiling: "5000000" │  ($5 USDC 上限)           │                     │
    │      meter:             │                           │                     │
    │        unit: "token"    │                           │                     │
    │        unitPrice: "30"  │  (0.00003 USDC/token)    │                     │
    │                        │                           │                     │
    │  [签署 Permit2          │                           │                     │
    │   amount = ceiling]     │                           │                     │
    │                        │                           │                     │
    │── Offer + Mandate ────►│                           │                     │
    │   cred: permit2         │  [Seller 执行 LLM 推理]   │                     │
    │                        │  [实际: 150K tokens       │                     │
    │                        │   = $0.45 = "450000"]     │                     │
    │                        │                           │                     │
    │                        │── settle(actual=450000) ─►│                     │
    │                        │  (Offer + Mandate +       │── submit tx ───────►│
    │                        │   actualAmount)            │   (扣 $0.45)        │
    │                        │                           │◄── confirmed ───────│
    │                        │◄── Receipt ──────────────│                     │
    │◄── 200 + LLM response ─│  settledAmount: "450000"  │                     │
    │                        │                           │                     │
```

**关键点**：Facilitator 扣取 `min(actualAmount, ceiling)` = $0.45，而非 $5。

### 6.3 ChannelIntent — 通道支付场景

**场景**：Buyer Agent 需要持续消费实时数据流，先存入 $10 开通通道，后续每次请求通过 voucher 递增支付。

```
  Buyer Agent              Seller (Data Stream)        Facilitator           Channel Contract
    │                        │                           │                     │
    │── GET /stream/setup ──►│                           │                     │
    │                        │                           │                     │
    │◄── 402 + PaymentOffer ─│                           │                     │
    │    intent:              │                           │                     │
    │      kind: channel      │                           │                     │
    │      deposit: "10000000"│  ($10 USDC)              │                     │
    │      lifetime: 86400    │  (24小时)                 │                     │
    │      minVoucherDelta:   │                           │                     │
    │        "10000"          │  ($0.01)                  │                     │
    │                        │                           │                     │
    │  [签署 deposit 授权]    │                           │                     │
    │                        │                           │                     │
    │── Offer + Mandate ────►│── forward ──────────────►│                     │
    │                        │                           │── openChannel ─────►│
    │                        │                           │   deposit $10       │
    │                        │                           │◄── channelId ───────│
    │                        │◄── Receipt ──────────────│                     │
    │◄── Receipt ────────────│  accessToken:             │                     │
    │    channelId: "0xCH01" │    kind: channel-id       │                     │
    │                        │    id: "0xCH01"           │                     │
    │                        │                           │                     │
    │    === 持续消费 (链下 voucher) ===                   │                     │
    │                        │                           │                     │
    │── GET /stream/data ───►│                           │                     │
    │   X-APP-Access:         │                           │                     │
    │     voucher(seq=1,      │                           │                     │
    │     cumAmt="100000")   │  [验签 + 放行]             │                     │
    │◄── data chunk 1 ──────│                           │                     │
    │                        │                           │                     │
    │── GET /stream/data ───►│                           │                     │
    │   voucher(seq=2,        │                           │                     │
    │   cumAmt="200000")     │                           │                     │
    │◄── data chunk 2 ──────│                           │                     │
    │                        │                           │                     │
    │    === 关闭通道 ===     │                           │                     │
    │                        │── closeChannel ──────────►│                     │
    │                        │   latest voucher(seq=N)   │── closeChannel ────►│
    │                        │                           │   settle cumAmt     │
    │                        │                           │◄── settled ─────────│
    │                        │                           │   (余额退还 Buyer)   │
    │                        │                           │                     │
```

### 6.4 EscrowIntent — 托管支付场景

**场景**：Buyer Agent 委托 Seller Agent 完成一篇研究报告，锁定 $100 到托管合约。评估者审核通过后释放资金。

```
  Buyer Agent              Seller Agent             Facilitator        Escrow Contract    Evaluator
    │                        │                         │                    │                 │
    │── POST /task ─────────►│                         │                    │                 │
    │   "写一篇AI支付研报"     │                         │                    │                 │
    │                        │                         │                    │                 │
    │◄── 402 + PaymentOffer ─│                         │                    │                 │
    │    intent:              │                         │                    │                 │
    │      kind: escrow       │                         │                    │                 │
    │      amount: "100000000"│  ($100 USDC)            │                    │                 │
    │      evaluator: 0xEval  │                         │                    │                 │
    │      deadline: T+7d     │                         │                    │                 │
    │                        │                         │                    │                 │
    │  [签署 Permit2 锁仓]    │                         │                    │                 │
    │                        │                         │                    │                 │
    │── Offer + Mandate ────►│── forward ─────────────►│                    │                 │
    │                        │                         │── createEscrow ───►│                 │
    │                        │                         │   lock $100        │                 │
    │                        │                         │◄── escrowId ───────│                 │
    │                        │◄── Receipt ─────────────│                    │                 │
    │◄── Receipt ────────────│                         │                    │                 │
    │                        │                         │                    │                 │
    │    === Seller 执行任务 + 交付 ===                  │                    │                 │
    │                        │                         │                    │                 │
    │◄── 交付研报 ───────────│                         │                    │                 │
    │                        │                         │                    │                 │
    │    === 评估 ===         │                         │                    │                 │
    │                        │                         │                    │── evaluate ────►│
    │                        │                         │                    │◄── approved ────│
    │                        │                         │◄── release ────────│                 │
    │                        │                         │   $100 → Seller    │                 │
    │                        │◄── Release Receipt ─────│                    │                 │
    │◄── 完成通知 ───────────│                         │                    │                 │
    │                        │                         │                    │                 │
```

**失败路径**：如果 Evaluator 判定 `rejected`，托管合约将 $100 退还 Buyer。
如果超过 `deadline` 仍未交付，资金自动退还 Buyer。

### 6.5 SubscriptionIntent — 订阅支付场景

**场景**：Buyer Agent 订阅 SaaS 数据分析服务，年付 $192 USDC（$16/月 × 12，年付优惠）。

```
  Buyer Agent              Seller (SaaS)            Facilitator        Subscription       Polygon
    │                        │                         │               Contract              │
    │── GET /api/v2 ────────►│                         │                  │                   │
    │                        │                         │                  │                   │
    │◄── 402 + PaymentOffer ─│                         │                  │                   │
    │    intent:              │                         │                  │                   │
    │      kind: subscription │                         │                  │                   │
    │      amountPerPeriod:   │                         │                  │                   │
    │        "16000000"       │  ($16/月)               │                  │                   │
    │      periodSec: 2592000 │  (30天)                 │                  │                   │
    │      maxPeriods: 12     │                         │                  │                   │
    │      initialCharge:     │                         │                  │                   │
    │        periodCount: 12  │                         │                  │                   │
    │        totalAmount:     │                         │                  │                   │
    │          "192000000"    │  ($192 年付)             │                  │                   │
    │                        │                         │                  │                   │
    │  [签署 Permit2-batch    │                         │                  │                   │
    │   含 termsBinding]      │                         │                  │                   │
    │                        │                         │                  │                   │
    │── Offer + Mandate ────►│── forward ─────────────►│                  │                   │
    │                        │                         │── subscribe() ──►│── transferFrom ──►│
    │                        │                         │   $192 (年付)     │                   │
    │                        │                         │◄── subId ────────│◄── confirmed ─────│
    │                        │◄── Receipt ─────────────│                  │                   │
    │◄── Receipt ────────────│  accessToken:            │                  │                   │
    │    subId: "sub_001"    │    kind: subscription-id │                  │                   │
    │                        │                         │                  │                   │
    │    === 后续访问 (周期 1-12) ===                    │                  │                   │
    │── GET /api/v2 ────────►│                         │                  │                   │
    │   X-APP-Access:         │── 查链上订阅状态 ───────►│                  │                   │
    │     subscription proof  │◄── active ──────────────│                  │                   │
    │◄── 200 + data ────────│                         │                  │                   │
    │                        │                         │                  │                   │
```

详细的 Seller 主动扣款流程见 §6.6。

### 6.6 订阅 Charge-by-Seller 流程 (Seller 主动扣款)

对于已激活的订阅，Seller 可以在每个周期开始时主动发起扣款，无需 Buyer 再次签署。
此流程依赖 Buyer 在初始 Mandate 中已授权的 Permit2-batch 签名。

```
  Buyer                    Seller                  Facilitator        Subscription      Polygon
    │                        │                         │               Contract           │
    │                        │                         │                  │                │
    │    === 周期 2 开始 ===  │                         │                  │                │
    │                        │── charge period 2 ─────►│                  │                │
    │                        │   (subId, period=2)     │── chargePeriod()►│── transferFrom►│
    │                        │                         │   16 USDC        │                │
    │                        │                         │◄── success ──────│◄── confirmed ─│
    │◄── charge receipt ────│◄── Receipt ─────────────│                  │                │
    │                        │                         │                  │                │
    │    === 周期 3 开始 ===  │                         │                  │                │
    │                        │── charge period 3 ─────►│                  │                │
    │                        │   (subId, period=3)     │── chargePeriod()►│── transferFrom►│
    │                        │                         │   16 USDC        │                │
    │                        │                         │◄── success ──────│◄── confirmed ─│
    │◄── charge receipt ────│◄── Receipt ─────────────│                  │                │
    │                        │                         │                  │                │
```

说明：链上订阅合约记录了 `termsBinding` 的条款哈希、已扣期数等状态，
确保 Seller 不能超限扣款。每次扣款都会验证：
1. 当前时间在允许的周期窗口内
2. 扣款金额 ≤ maxAmountPerPeriod
3. 已扣期数 < maxPeriods
4. termsHash 匹配

---
### 6.7 退款流程示例

**场景：Buyer 订阅 4 个月后退订，按比例退款。**

```
  Buyer                    Seller                  Facilitator           Polygon
    │                        │                         │                    │
    │── cancel subscription ►│                         │                    │
    │                        │                         │                    │
    │                        │  [计算退款: 年付192 USDC,                    │
    │                        │   已用 4 期, 退 8 期 =                       │
    │                        │   128 USDC]             │                    │
    │                        │                         │                    │
    │                        │── PaymentRefund ───────►│                    │
    │                        │   kind: prorated         │                    │
    │                        │   amount: 128 USDC      │                    │
    │                        │   + permit2-pull cred   │── transferFrom ───►│
    │                        │                         │   128 USDC to Buyer│
    │                        │                         │◄── confirmed ─────│
    │◄── RefundReceipt ─────│◄── RefundReceipt ──────│                    │
    │    (128 USDC refunded) │                         │                    │
    │                        │                         │                    │
```

---
### 6.8 卡支付场景 (Mastercard)

**场景：Buyer Agent 使用 Mastercard 网络代币支付 API 调用费用。**

这是 APP/1 意图模型的核心优势体现：卡支付与链上支付使用**完全相同的协议流程**，
仅凭证类型（credential kind）不同。Seller 无需关心 Buyer 使用哪种支付方式。

```
  Buyer Agent              Seller                  Facilitator              MPGS / Mastercard
    │                        │                         │                         │
    │── GET /api/v1 ────────►│                         │                         │
    │                        │                         │                         │
    │◄── 402 + PaymentOffer ─│                         │                         │
    │    intent: exact       │                         │                         │
    │    amount: "500"       │                         │                         │
    │    (USD cents)         │                         │                         │
    │    signingHint:        │                         │                         │
    │      credentialTypes:  │                         │                         │
    │        [eip3009,       │                         │                         │
    │         card-token]    │                         │                         │
    │      cardPayment:      │                         │                         │
    │        enrollmentUrl,  │                         │                         │
    │        currencies:[USD]│                         │                         │
    │                        │                         │                         │
    │  [Buyer picks          │                         │                         │
    │   card-token cred]     │                         │                         │
    │                        │                         │                         │
    │── PaymentMandate ─────────────────────────────►│                         │
    │   credential:          │                         │                         │
    │     kind: card-token   │                         │                         │
    │     token: (ref ID)    │                         │                         │
    │     agreementId: ...   │                         │                         │
    │     cardNetwork:       │                         │                         │
    │       mastercard       │                         │                         │
    │                        │                         │                         │
    │                        │                         │── PAY (MIT) ──────────►│
    │                        │                         │   token + agreementId   │
    │                        │                         │   amount: $5.00         │
    │                        │                         │                         │
    │                        │                         │◄── AUTH CODE 123456 ───│
    │                        │                         │    responseCode: "00"   │
    │                        │                         │    transactionRef: ...  │
    │                        │                         │                         │
    │◄── PaymentReceipt ────────────────────────────│                         │
    │    status: success     │                         │                         │
    │    cardSettlement:     │                         │                         │
    │      cardNetwork:      │                         │                         │
    │        mastercard      │                         │                         │
    │      authCode: 123456  │                         │                         │
    │      last4: "4242"     │                         │                         │
    │      responseCode: "00"│                         │                         │
    │      settledAmount:    │                         │                         │
    │        "500"           │                         │                         │
    │      currency: "USD"   │                         │                         │
    │    + accessToken       │                         │                         │
    │                        │                         │                         │
    │── GET /api/v1 ────────►│                         │                         │
    │   + X-APP-Access       │                         │                         │
    │◄── 200 + data ────────│                         │                         │
    │                        │                         │                         │
```

**关键观察：与链上支付的统一性**

| 步骤           | 链上支付 (eip3009)              | 卡支付 (card-token)              |
|---------------|--------------------------------|----------------------------------|
| Offer         | 完全相同                        | 完全相同                          |
| Mandate       | credential.kind = 'eip3009'    | credential.kind = 'card-token'   |
| Facilitator   | 提交链上交易                    | 调 MPGS PAY API (MIT)            |
| Receipt       | onchain: { txHash, ... }       | cardSettlement: { authCode, ... }|
| AccessProof   | 完全相同                        | 完全相同                          |

Seller 的 Offer 同时声明 `credentialTypes: ["eip3009", "permit2", "card-token"]`，
Buyer Agent 根据自身持有的凭证自动选择最优支付方式。这就是意图-凭证解耦的价值。

**完整 PaymentMandate JSON 示例（卡支付）：**

```json
{
  "protocol": "app/1",
  "offerRef": {
    "offerId": "f7e6d5c4-b3a2-4190-8876-543210abcdef",
    "offerHash": "0xabc123..."
  },
  "payer": {
    "address": "buyer-agent-001",
    "role": "buyer"
  },
  "credential": {
    "kind": "card-token",
    "token": "cardTokenRef_abc123",
    "agreementId": "MIT_AGR_20260101_001",
    "cardNetwork": "mastercard",
    "tokenType": "network",
    "expiryMonth": "12",
    "expiryYear": "2028"
  },
  "signedAt": "2026-05-14T15:30:00Z"
}
```

> **注意**：上述 `token` 字段在 Facilitator-hosted 模式下是 Facilitator 内部的索引 ID（`cardTokenRefId`），
> 而非真实的 MDES 网络代币。Facilitator 内部查找真实 token 并调用卡网络 API。

---
## 7. Facilitator 统一 API

本节定义 Facilitator 对外暴露的统一 API。Facilitator 作为支付中继，为 Seller 提供标准化的结算接口。

### API 设计原则

1. **统一入口 `/settle`** — 所有支付结算通过同一个端点，Facilitator 根据 `offer.intent.kind` 内部路由到对应的 handler。
2. **offerId 作为唯一关联键** — 所有后续操作 (查询、扣款、退款、取消) 均以 offerId 作为资源路径的关联键。
3. **同步阻塞等待结果** — settle 接口同步等待链上确认或卡网络授权完成后返回，调用方无需轮询。
4. **status 取值** — `"success"` | `"timeout"` | `"failed"`，语义清晰无歧义。

### 接口列表

```
# 核心结算
POST /api/v1/pay/settle                          # 通用结算入口 (Seller 提交 Offer + Mandate)

# 按 offerId 查询与操作
GET  /api/v1/pay/offers/{offerId}                # 查询支付状态
GET  /api/v1/pay/offers/{offerId}/charges        # 查询扣款历史 (订阅)
GET  /api/v1/pay/offers/{offerId}/refunds        # 查询退款历史

# 后续操作 (根据 intent 类型)
POST /api/v1/pay/offers/{offerId}/charge         # 订阅周期扣款 (Seller 发起)
POST /api/v1/pay/offers/{offerId}/cancel         # 取消 (订阅/通道/托管)
POST /api/v1/pay/offers/{offerId}/close          # 关闭通道
POST /api/v1/pay/offers/{offerId}/release        # 释放托管
POST /api/v1/pay/offers/{offerId}/refund         # 退款 (通用)
```

### settle 接口详细设计

```
POST /api/v1/pay/settle
Content-Type: application/json

{
  "offer": { <PaymentOffer> },
  "mandate": { <PaymentMandate> }
}
```

**请求说明**：
- Seller 收到 Buyer 回传的 (Offer, Mandate) 对后，直接转发给 Facilitator
- Facilitator 先验证 `keccak256(canonical(offer)) == mandate.offerRef.offerHash`
- 然后根据 `offer.intent.kind` 路由到具体 handler

**响应 (成功)**：

```json
{
  "code": "0",
  "data": {
    "success": true,
    "offerId": "f7e6d5c4-b3a2-4190-8876-543210abcdef",
    "status": "success",
    "transaction": "0xabc123...",
    "network": "eip155:196",
    "settledAmount": "1000000",
    "onchain": {
      "txHash": "0xabc123...",
      "blockNumber": 12345678,
      "confirmations": 1
    },
    "cardSettlement": null,
    "accessToken": "eyJhbGciOiJFZERTQSIs..."
  }
}
```

**响应 (失败)**：

```json
{
  "code": "50000",
  "data": {
    "success": false,
    "offerId": "f7e6d5c4-b3a2-4190-8876-543210abcdef",
    "status": "failed",
    "failure": {
      "code": "INSUFFICIENT_FUNDS",
      "message": "Buyer balance insufficient for the requested amount"
    }
  }
}
```

### charge 接口 (订阅周期扣款)

Seller 在每个订阅周期开始时调用此接口，发起新一期扣款。
Facilitator 使用初始 Mandate 中的 Permit2-batch 签名执行链上扣款。

```
POST /api/v1/pay/offers/{offerId}/charge
Content-Type: application/json

{}
```

空 body — 合约使用预设的 `amountPerPeriod` 自动扣款。
Facilitator 内部验证：当前时间在允许的周期窗口内、已扣期数 < maxPeriods、金额 ≤ maxAmountPerPeriod。

**响应**：

```json
{
  "code": "0",
  "data": {
    "success": true,
    "offerId": "...",
    "period": 3,
    "chargedAmount": "16000000",
    "transaction": "0x..."
  }
}
```

### cancel 接口

取消进行中的支付关系 (订阅/通道/托管)。

```
POST /api/v1/pay/offers/{offerId}/cancel
Content-Type: application/json

{
  "reason": "subscription_cancel"
}
```

- 订阅：停止后续扣款，当前周期仍有效
- 通道：触发通道关闭流程 (进入 disputePeriod)
- 托管：如果未交付完成，触发退款流程

### refund 接口 (同步)

Seller 发起退款请求。Facilitator 同步执行链上退款交易或卡网络退款。

```
POST /api/v1/pay/offers/{offerId}/refund
Content-Type: application/json

{
  "refund": {
    "protocol": "app/1",
    "offerId": "f7e6d5c4-b3a2-4190-8876-543210abcdef",
    "refunder": "0xSeller...",
    "refundTo": "0xBuyer...",
    "intent": {
      "kind": "partial",
      "amount": "500000",
      "reason": "service_failure"
    },
    "credential": {
      "kind": "eip3009-refund",
      "from": "0xSeller...",
      "to": "0xBuyer...",
      "value": "500000",
      "validAfter": 0,
      "validBefore": 1718400000,
      "nonce": "0x...",
      "v": 28,
      "r": "0x...",
      "s": "0x..."
    },
    "signedAt": 1718313600,
    "validBefore": 1718400000
  }
}
```

**响应**：

```json
{
  "code": "0",
  "data": {
    "success": true,
    "offerId": "...",
    "refundAmount": "500000",
    "status": "success",
    "transaction": "0x..."
  }
}
```

### close 接口 (关闭通道)

```
POST /api/v1/pay/offers/{offerId}/close
Content-Type: application/json

{
  "finalVoucher": { <ChannelVoucherCred> }
}
```

### release 接口 (释放托管)

```
POST /api/v1/pay/offers/{offerId}/release
Content-Type: application/json

{
  "evaluationResult": "approved",
  "evaluatorSignature": "0x..."
}
```

### 内部路由逻辑

Facilitator 收到 settle 请求后，按以下步骤处理：

```
1. 验证 keccak256(canonical(offer)) == mandate.offerRef.offerHash
   → 失败则返回 OFFER_HASH_MISMATCH

2. 读取 offer.intent.kind
   → exact | metered | channel | escrow | subscription

3. 读取 mandate.credential.kind
   → eip3009 | permit2 | permit2-batch | channel-voucher | card-token | siwx

4. (intent.kind, credential.kind) 组合路由到具体 handler:

   ┌──────────────┬──────────────┬──────────────────────────────┐
   │ intent.kind  │ cred.kind    │ handler                      │
   ├──────────────┼──────────────┼──────────────────────────────┤
   │ exact        │ eip3009      │ ExactEIP3009Handler          │
   │ exact        │ permit2      │ ExactPermit2Handler          │
   │ exact        │ card-token   │ ExactCardHandler             │
   │ metered      │ permit2      │ MeteredPermit2Handler        │
   │ metered      │ card-token   │ MeteredCardHandler           │
   │ channel      │ eip3009      │ ChannelOpenHandler           │
   │ escrow       │ permit2      │ EscrowLockHandler            │
   │ subscription │ permit2-batch│ SubscriptionActivateHandler  │
   │ subscription │ card-token   │ SubscriptionCardHandler      │
   └──────────────┴──────────────┴──────────────────────────────┘

5. 执行结算 (链上交易 or 卡网络 PAY API)

6. 等待确认 (链上 block confirmation or 卡网络 authorization)

7. 构建并返回 PaymentReceipt
```

---
## 8. 与 x402 / MPP 的对比

### 8.1 综合对比表

```
┌──────────────────────┬─────────────────────┬─────────────────────┬──────────────────────┐
│ 维度                  │ APP/1 (Intent Model)│ x402 V2             │ MPP                  │
├──────────────────────┼─────────────────────┼─────────────────────┼──────────────────────┤
│ 类型安全              │ ✅ Tagged union      │ ⚠️ 扁平字段          │ ⚠️ 部分结构化         │
│                      │ 编译时检查意图字段   │ 可选字段组合,运行时  │ metered 有结构,       │
│                      │ 合法性              │ 才能发现非法组合     │ 其他场景较松散        │
│                      │                     │                     │                      │
│ 字段冗余              │ ✅ 零冗余            │ ❌ 高冗余            │ ⚠️ 中等冗余           │
│                      │ 每种意图只有必需字段 │ amount/maxAmount/    │ 部分字段多意图共享    │
│                      │                     │ ceiling 等同时存在   │                      │
│                      │                     │                     │                      │
│ 金额语义              │ ✅ 意图内明确        │ ❌ 含义依上下文变化   │ ⚠️ 基本明确           │
│                      │ exact.amount 就是   │ amount 可能是精确    │ amount vs ceiling    │
│                      │ 精确值, metered.    │ 值/上限/周期值       │ 有区分但不够完整      │
│                      │ ceiling 就是上限     │                     │                      │
│                      │                     │                     │                      │
│ 持久访问模型          │ ✅ AccessProof       │ ⚠️ 仅 bearer token   │ ⚠️ session-based      │
│                      │ subscription/       │ 单一访问令牌模式     │ 有会话概念但不够      │
│                      │ channel/siwx 三种   │                     │ 结构化               │
│                      │                     │                     │                      │
│ 多意图支持            │ ✅ 5种独立意图       │ ❌ 单一 payload      │ ⚠️ 2种(exact/metered) │
│                      │ exact/metered/      │ 所有场景共用一个     │ 无 escrow/channel/    │
│                      │ channel/escrow/sub  │ 数据结构            │ subscription          │
│                      │                     │                     │                      │
│ 传输无关性            │ ✅ 完全解耦          │ ⚠️ HTTP 402 强绑定   │ ⚠️ HTTP 为主          │
│                      │ HTTP/IM/MCP/WS      │ 其他传输需要适配     │ 有一定的 HTTP 假设    │
│                      │                     │                     │                      │
│ 意图-凭证解耦         │ ✅ 完全解耦          │ ❌ 耦合              │ ⚠️ 部分解耦           │
│                      │ 任何意图可配合任何   │ 凭证格式与支付方式   │ 凭证与 metered 有     │
│                      │ 兼容的凭证类型       │ 混杂在同一结构中     │ 一定绑定              │
│                      │                     │                     │                      │
│ 防劫持设计            │ ✅ offerHash绑定     │ ⚠️ 无结构化绑定      │ ⚠️ 有限保护           │
│                      │ + termsBinding      │ 签名不包含完整的     │ 有 nonce 但无         │
│                      │ + EIP-712 witness   │ offer 语义          │ 条款级绑定            │
│                      │                     │                     │                      │
│ 调试友好度            │ ✅ 自描述 JSON       │ ⚠️ 需查文档理解字段  │ ⚠️ 中等               │
│                      │ kind 标签直接表明    │ 字段含义依赖上下文   │ 有一定的结构但不够    │
│                      │ 业务语义             │                     │ 自描述                │
│                      │                     │                     │                      │
│ 版本管理              │ ✅ protocol: app/1   │ ⚠️ 隐式版本          │ ⚠️ 版本管理不明确     │
│                      │ 明确的版本号,        │ 通过字段存在性推断   │                      │
│                      │ 支持渐进升级         │ 版本                │                      │
│                      │                     │                     │                      │
│ 退款原语              │ ✅ 完整退款协议      │ ❌ 无退款机制        │ ❌ 无退款机制         │
│                      │ 4种退款意图 +        │ 退款完全在链下/      │ 同 x402              │
│                      │ 5种退款凭证 +        │ 应用层处理           │                      │
│                      │ 跨意图退款矩阵       │                     │                      │
├──────────────────────┼─────────────────────┼─────────────────────┼──────────────────────┤
│ 卡网络支付            │ ✅ card-token        │ ❌ 仅链上            │ ❌ 仅链上             │
│                      │ credential 支持      │ 无传统卡网络支付     │ 无传统卡网络支付      │
│                      │ Mastercard/Visa/Amex │ 通道                │ 通道                 │
│                      │ MIT + 网络代币化     │                     │                      │
└──────────────────────┴─────────────────────┴─────────────────────┴──────────────────────┘
```

### 8.2 逐维度分析

#### 类型安全

APP/1 的 tagged union 设计是最大的差异化优势。以 TypeScript 为例：

```typescript
// APP/1 — 编译时就能检查
function handleIntent(intent: PaymentIntent) {
  switch (intent.kind) {
    case 'exact':
      // TypeScript 知道 intent.amount 存在
      console.log(intent.amount);
      break;
    case 'metered':
      // TypeScript 知道 intent.ceiling 和 intent.meter 存在
      console.log(intent.ceiling, intent.meter.unitPrice);
      break;
    // 编译器会警告未处理的 case
  }
}

// x402 V2 — 运行时才能发现问题
function handleX402(payload: X402Payload) {
  if (payload.amount && !payload.maxAmount) {
    // 可能是精确支付... 也可能是字段遗漏
  }
}
```

#### 意图-凭证解耦

APP/1 将"要做什么" (Intent) 和"怎么授权" (Credential) 完全分离。
同一个 ExactIntent 可以用 EIP-3009 或 Permit2 签署，Seller 无需修改 Offer。
x402 V2 中凭证格式和支付参数混杂在同一个 payload 中，更换签名方式需要重新设计 payload。

#### 退款原语

退款是 APP/1 独有的协议级特性。x402 和 MPP 都假设退款在链下或应用层处理，
这在 Agent-to-Agent 场景中不可接受——两个 AI Agent 之间没有"客服电话"。
APP/1 的退款协议使退款流程同样结构化、可验证、可审计。

---
## 9. 安全模型

### 9.1 威胁模型

```
┌────┬────────────────────────┬─────────────────────────────┬───────────────────────────────────┐
│ #  │ 攻击向量                │ 描述                         │ 防御措施                          │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 1  │ Offer 篡改              │ 中间人修改 Offer 的 payee   │ Mandate 中的 offerHash 绑定;      │
│    │                        │ 或 amount 字段              │ Seller 可选签名 Offer             │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 2  │ 签名重放                │ 旧的 Mandate 签名被重新提交 │ EIP-3009 nonce 唯一性;            │
│    │                        │                             │ Permit2 nonce 单次使用;           │
│    │                        │                             │ Channel voucher seq 单调递增      │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 3  │ 订阅条款篡改            │ Facilitator 用同一签名在     │ termsBinding 将条款哈希编入       │
│    │                        │ 不同条款下扣款              │ Permit2 witness，链上合约验证     │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 4  │ 超额扣款                │ Facilitator 扣除超过        │ Permit2 permitted.amount = ceiling│
│    │                        │ ceiling 的金额              │ 链上合约强制执行上限              │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 5  │ 通道状态伪造            │ Seller 提交不利于 Buyer 的  │ disputePeriod 内 Buyer 可提交      │
│    │                        │ 最终状态                    │ 更新的 voucher 挑战               │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 6  │ 托管资金盗取            │ Evaluator 与 Seller 串通    │ 托管条款在链上不可修改;           │
│    │                        │ 虚假释放资金                │ disputeWindowSec 给 Buyer 挑战期; │
│    │                        │                             │ 可选多签 evaluator                │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 7  │ 时间锁定攻击            │ 恶意延迟 Mandate 提交直到   │ validBefore 强制过期;             │
│    │                        │ 对 Buyer 不利的时机          │ Permit2 deadline 独立约束         │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 8  │ 退款凭证盗用            │ 退款签名被截获并被非退款     │ RefundCredential 的 to 字段固定   │
│    │                        │ 接收方使用                  │ 为原始 Buyer; 链上验证接收方      │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 9  │ Offer 过期利用          │ 使用过期 Offer 生成的       │ Facilitator 验证 Offer.validBefore│
│    │                        │ Mandate 进行支付            │ offerHash 绑定确保一致性          │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 10 │ 协议降级攻击            │ 中间人修改 protocol 字段    │ 协议版本包含在签名范围内;         │
│    │                        │ 强制使用旧版不安全协议      │ 未知 protocol 值被拒绝            │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 11 │ 恶意 Facilitator       │ Facilitator 窃取凭证        │ Permit2 spender 限定;             │
│    │                        │ 进行非授权交易              │ 凭证绑定特定 offerHash;           │
│    │                        │                             │ 链上合约校验所有参数              │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 12 │ 元数据泄露              │ 通过 HTTP Header 泄露       │ 敏感字段加密传输 (HTTPS);         │
│    │                        │ 支付信息                    │ Facilitator 公钥可加密 Mandate    │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 13 │ 卡 Token 泄露          │ 网络代币被窃取用于未授权    │ PCI DSS 合规环境存储;             │
│    │                        │ 交易                        │ Facilitator 托管 token，Agent 仅  │
│    │                        │                             │ 持有 refId; MIT 需 agreementId   │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 14 │ MIT 滥用               │ Facilitator 利用 agreement  │ agreementId 限定商户+金额范围;    │
│    │                        │ 发起超范围的商户发起交易     │ Facilitator 风控引擎限额;         │
│    │                        │                             │ 发卡行 MIT 监控 + 持卡人通知     │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 15 │ 卡网络退单/Chargeback  │ 持卡人发起争议退单造成      │ 完整审计追踪 (Offer→Mandate→      │
│    │                        │ 商户资金损失                │ Receipt); 3DS 认证记录转移       │
│    │                        │                             │ 举证责任; PaymentReceipt 存证    │
├────┼────────────────────────┼─────────────────────────────┼───────────────────────────────────┤
│ 16 │ 卡号绑定劫持            │ enrollmentUrl 被替换为      │ enrollmentUrl 必须 HTTPS;         │
│    │                        │ 钓鱼页面窃取卡信息          │ 3DS 认证验证发卡行域名;           │
│    │                        │                             │ Facilitator 公钥固定绑定          │
└────┴────────────────────────┴─────────────────────────────┴───────────────────────────────────┘
```

### 9.2 EIP-712 绑定设计

#### MandateBinding — 通用 Mandate 绑定

所有 Mandate 的签名都包含以下 EIP-712 结构，将业务语义绑定到链上签名中：

```typescript
/**
 * EIP-712 TypeHash:
 * MandateBinding(bytes32 offerHash,address payer,address payee,uint256 amount,uint256 validBefore)
 */
interface MandateBinding {
  /** Offer 内容的 keccak256 哈希 */
  offerHash: HexString;

  /** 付款方地址 */
  payer: HexString;

  /** 收款方地址 */
  payee: HexString;

  /** 金额 (对 exact = amount, 对 metered = ceiling, 对 channel = deposit) */
  amount: Amount;

  /** 有效截止时间 (unix timestamp) */
  validBefore: number;
}
```

MandateBinding 被编码为 EIP-3009 / Permit2 签名中的 witness 字段。
这意味着即使凭证的 `value/amount` 字段被篡改，签名也会失效，
因为 `offerHash` 锁定了完整的业务条款。

#### SubscriptionTermsBinding — 订阅条款绑定

专门用于 SubscriptionIntent 的增强绑定，防止条款篡改：

```
EIP-712 TypeHash:
SubscriptionTermsBinding(
  bytes32 termsHash,
  bytes16 offerId,
  uint32 maxPeriods,
  uint256 maxAmountPerPeriod,
  uint64 startTimestamp,
  uint32 periodSec
)
```

此结构被编码为 Permit2-batch 签名的 witness。链上订阅合约在每次扣款时验证：
1. `keccak256(canonicalJSON(subscriptionIntent))` == `termsHash`
2. `currentPeriod` <= `maxPeriods`
3. `chargeAmount` <= `maxAmountPerPeriod`
4. `block.timestamp` 在 `startTimestamp + (period-1) * periodSec` 窗口内

### 9.3 防重放矩阵

```
┌────────────────────┬──────────────────────┬─────────────────────────────────────┐
│ 凭证类型            │ 防重放机制            │ 说明                                │
├────────────────────┼──────────────────────┼─────────────────────────────────────┤
│ eip3009            │ nonce (bytes32)      │ 链上合约记录已使用的 nonce,          │
│                    │                      │ 重复提交会 revert                   │
├────────────────────┼──────────────────────┼─────────────────────────────────────┤
│ permit2            │ nonce (uint256)      │ Permit2 合约的 nonce 位图机制,       │
│                    │                      │ 每个 nonce 只能使用一次             │
├────────────────────┼──────────────────────┼─────────────────────────────────────┤
│ permit2-batch      │ nonce (uint256)      │ 同 permit2, 但一个 nonce 对应       │
│                    │ + termsBinding       │ 一组批量授权; termsBinding 额外      │
│                    │                      │ 约束每期只能扣一次                  │
├────────────────────┼──────────────────────┼─────────────────────────────────────┤
│ channel-voucher    │ seq (uint64)         │ 合约只接受 seq 严格递增的 voucher;   │
│                    │                      │ 关闭通道时使用最大 seq 的 voucher   │
├────────────────────┼──────────────────────┼─────────────────────────────────────┤
│ siwx               │ nonce + issuedAt     │ 服务端记录已使用的 nonce;            │
│                    │ + expiresAt          │ 过期的 SIWX 消息被拒绝              │
└────────────────────┴──────────────────────┴─────────────────────────────────────┘
```

### 9.4 防劫持矩阵

```
┌────────────────────┬──────────────────────────┬──────────────────────────────────┐
│ 劫持场景            │ 攻击方式                  │ 防御措施                          │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ Offer payee 替换   │ MITM 将 payee 替换为攻击  │ offerHash 包含 payee;            │
│                    │ 者地址                    │ EIP-3009 的 to 字段锁定 payee;   │
│                    │                          │ Permit2 的 spender 锁定合约      │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ Offer amount 篡改  │ MITM 增大 Offer 中的金额  │ offerHash 包含 intent;           │
│                    │                          │ 凭证金额与 intent 金额必须匹配   │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ Mandate 截获重放   │ 窃取 Mandate 用于其他     │ offerRef.offerHash 绑定特定Offer;│
│                    │ Offer 的支付              │ 凭证中的参数严格对应             │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ 订阅条款降级       │ 将年付条款替换为月付条款   │ termsBinding.termsHash 锁定;     │
│                    │ 以更高费率扣款            │ 链上合约逐字段验证               │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ Facilitator 替换   │ 将 Mandate 发送给恶意     │ Permit2 spender 锁定;            │
│                    │ Facilitator              │ EIP-3009 to 锁定                 │
├────────────────────┼──────────────────────────┼──────────────────────────────────┤
│ 通道状态回滚       │ 提交旧的 voucher 关闭通道 │ seq 单调递增; disputePeriod 内   │
│                    │                          │ 可提交更新状态                   │
└────────────────────┴──────────────────────────┴──────────────────────────────────┘
```

### 9.5 Fail-Closed 原则

协议遵循 fail-closed (默认拒绝) 原则：

1. **未知 `kind` 值** — 如果 PaymentIntent、PaymentCredential、RefundIntent 等 tagged union 
   中出现未知的 `kind` 值，处理方必须拒绝整个消息，返回 `UNKNOWN_INTENT_KIND` 错误。

2. **未知字段** — 如果消息中出现未在协议规范中定义的字段，处理方应忽略这些字段但记录警告。
   关键安全字段 (金额、地址、签名) 不适用此规则——任何非预期的安全字段都应导致拒绝。

3. **版本不匹配** — 如果 `protocol` 字段不是当前支持的版本，必须拒绝消息。
   版本升级通过内容协商进行，不通过静默兼容。

4. **签名验证失败** — 任何签名验证失败都必须立即终止处理流程，不尝试降级或回退。

5. **时间约束** — 所有 `validBefore`、`deadline`、`expiresAt` 约束采用严格的小于 (not ≤) 比较。
   当前时间恰好等于截止时间时，视为过期。

---
## 10. 优势与局限

### 10.1 优势

#### 10.1.1 开发者友好 — Stripe-like 心智模型

APP/1 的意图模型为开发者提供了类似 Stripe 的使用体验：

- **ExactIntent** ≈ Stripe Charges — 简单的一次性支付
- **MeteredIntent** ≈ Stripe Usage Records — 按用量计费
- **SubscriptionIntent** ≈ Stripe Subscriptions — 周期性扣款
- **EscrowIntent** ≈ Stripe Connect with Escrow — 托管支付

开发者不需要理解底层的 EIP-3009 / Permit2 细节，只需选择合适的意图类型、
填写业务参数，协议会自动匹配正确的凭证格式和执行路径。

#### 10.1.2 x402 / MPP 互操作性

APP/1 可以与 x402 V2 和 MPP 互操作：

- **x402 兼容层**：一个简单的适配器可以将 x402 的扁平 payload 映射为 ExactIntent 或 MeteredIntent。
  反方向，APP/1 的 ExactIntent 可以降级为 x402 payload。

- **MPP 兼容层**：MPP 的 metered 概念直接对应 MeteredIntent。
  APP/1 增加了 ceiling 上限等 MPP 缺少的字段，但核心语义一致。

- **HTTP 402 流程**：APP/1 复用了 x402 的 HTTP 402 触发机制，
  现有的 x402 客户端只需升级解析器即可支持 APP/1。

#### 10.1.3 法律/财务映射清晰

每种意图类型对应一类清晰的商业合同模式：

| 意图类型           | 对应合同模式          | 会计处理              |
|--------------------|----------------------|----------------------|
| ExactIntent        | 即时买卖合同          | 确认收入/成本         |
| MeteredIntent      | 按量计费服务合同      | 应计收入/成本         |
| ChannelIntent      | 预付费框架协议        | 预收款→按消耗确认     |
| EscrowIntent       | 任务委托交付合同      | 交付通过后确认收入    |
| SubscriptionIntent | 订阅服务合同          | 递延收入分期确认      |

这使得企业级用户可以直接将协议消息映射到 ERP / 财务系统中，
无需额外的语义翻译层。

### 10.2 局限

#### 10.2.1 意图爆炸风险

随着新的业务场景出现，可能需要不断添加新的意图类型：

- 拍卖意图 (AuctionIntent)?
- 分期付款意图 (InstallmentIntent)?
- 捐赠意图 (DonationIntent)?

每种新意图都需要：
1. 定义完整的 TypeScript 接口
2. 实现对应的 Facilitator 处理逻辑
3. 设计兼容的 RefundCredential
4. 更新跨意图退款矩阵
5. 编写新的安全分析

**缓解策略**：v1 版本保持意图类型集固定，后续版本可通过新增 `kind` 值扩展意图类型。

#### 10.2.2 跨意图约束重复

某些字段在多个意图中重复出现（如 `memo`、`meter`），这是 tagged union 设计的固有代价。
例如 `meter` 同时出现在 MeteredIntent、ChannelIntent、SubscriptionIntent 中。

**缓解策略**：通过共享的基础接口（如 `MeterDef`）减少定义重复。
运行时可以使用类型工具函数提取公共字段。

#### 10.2.3 无法表达任意 Agent 授权边界

APP/1 的意图是预定义的，无法表达任意的 Agent 授权逻辑。例如：

- "只允许在工作日支付"
- "总支出不超过日预算的 30%"
- "只允许支付给白名单中的地址"

这些约束需要在 Agent 的本地策略引擎中实现，协议本身不提供通用的授权表达能力。

**缓解策略**：完整的授权边界管理应由上层的 Agent 框架负责，协议本身专注于支付语义。

#### 10.2.4 每种意图有独立的"重复执行"机制

- MeteredIntent 为单次请求，Seller 执行后报告实际用量
- ChannelIntent 通过 `voucher seq` 管理递增支付
- SubscriptionIntent 通过 `periodSec` 和 `maxPeriods` 管理周期扣款

这三种意图的执行模式各不相同，但在某些场景下有相似需求。
这增加了 Facilitator 的实现复杂度——需要为每种意图维护独立的状态机。

**缓解策略**：在 Facilitator SDK 中提供统一的"重复执行"抽象层，
但协议层保持意图独立以确保类型安全。

---
## 11. 附录

### 11.1 完整字段参考表

#### PaymentOffer 字段

```
┌──────────────┬──────────────────┬──────────┬───────────────────────────────────────┐
│ 字段          │ 类型              │ 必填     │ 说明                                  │
├──────────────┼──────────────────┼──────────┼───────────────────────────────────────┤
│ protocol     │ 'app/1'          │ ✅       │ 协议版本标识                           │
│ offerId      │ UUID             │ ✅       │ Offer 唯一标识                        │
│ network      │ ChainRef         │ ✅       │ 目标链 (CAIP-2)                       │
│ asset        │ AssetRef         │ ✅       │ 支付资产                    │
│ payee        │ PartyRef         │ ✅       │ 收款方地址                  │
│ intent       │ PaymentIntent    │ ✅       │ 支付意图 (tagged union)               │
│ mode         │ 'instant'|       │ ✅       │ Offer 模式                            │
│              │ 'persistent'     │          │                                       │
│ access       │ AccessSpec       │ ❌       │ 访问控制规格                           │
│ facilitator  │ FacilitatorRef   │ ❌       │ 推荐的促成方                           │
│ validBefore  │ Timestamp        │ ✅       │ 有效截止时间                           │
│ resource     │ ResourceDesc     │ ❌       │ 被保护资源描述                         │
│ signingHint  │ SigningHint      │ ✅       │ 签名提示                              │
│ signature    │ HexString        │ ❌       │ Seller 对 Offer 的签名                │
└──────────────┴──────────────────┴──────────┴───────────────────────────────────────┘
```

#### PaymentMandate 字段

```
┌──────────────────┬──────────────────────┬──────────┬─────────────────────────────────┐
│ 字段              │ 类型                  │ 必填     │ 说明                            │
├──────────────────┼──────────────────────┼──────────┼─────────────────────────────────┤
│ protocol         │ 'app/1'              │ ✅       │ 协议版本标识                     │
│ offerRef         │ OfferRef             │ ✅       │ 对应的 Offer 引用 (offerId 是唯一业务键) │
│ payer            │ PartyRef             │ ✅       │ 付款方地址                      │
│ credential       │ PaymentCredential    │ ✅       │ 支付凭证 (tagged union)         │
│ signedAt         │ Timestamp            │ ✅       │ 签署时间                        │
│ mandateSignature │ HexString            │ ❌       │ Buyer 对 Mandate 的签名         │
└──────────────────┴──────────────────────┴──────────┴─────────────────────────────────┘
```

#### PaymentReceipt 字段

```
┌──────────────────┬──────────────────────┬──────────┬─────────────────────────────────┐
│ 字段              │ 类型                  │ 必填     │ 说明                            │
├──────────────────┼──────────────────────┼──────────┼─────────────────────────────────┤
│ protocol         │ 'app/1'              │ ✅       │ 协议版本标识                     │
│ offerId          │ UUID                 │ ✅       │ 关联的 Offer ID (唯一业务关联键)  │
│ status           │ 'success'|'pending'| │ ✅       │ 支付状态                        │
│                  │ 'failed'            │          │                                 │
│ settledAmount    │ Amount               │ ❌       │ 实际支付金额                     │
│ onchain          │ OnchainInfo          │ ❌       │ 链上交易信息                     │
│ accessToken      │ string               │ ❌       │ 访问令牌                        │
│ failure          │ FailureInfo          │ ❌       │ 失败信息                        │
│ refunds          │ RefundIndex[]        │ ❌       │ 退款记录索引                     │
│ signature        │ HexString            │ ✅       │ Facilitator 签名                │
│ issuedAt         │ Timestamp            │ ✅       │ 生成时间                        │
└──────────────────┴──────────────────────┴──────────┴─────────────────────────────────┘
```

#### PaymentRefund 字段

```
┌──────────────────┬──────────────────────┬──────────┬─────────────────────────────────┐
│ 字段              │ 类型                  │ 必填     │ 说明                            │
├──────────────────┼──────────────────────┼──────────┼─────────────────────────────────┤
│ protocol         │ 'app/1'              │ ✅       │ 协议版本标识                     │
│ offerId          │ UUID                 │ ✅       │ 关联的原始支付 Offer ID          │
│ refunder         │ PartyRef             │ ✅       │ 退款发起方 (通常是 Seller)       │
│ refundTo         │ PartyRef             │ ✅       │ 退款接收方 (通常是原 Buyer)      │
│ intent           │ RefundIntent         │ ✅       │ 退款意图                        │
│ credential       │ RefundCredential     │ ✅       │ 退款凭证                        │
│ signedAt         │ number               │ ✅       │ 签名时间                        │
│ validBefore      │ number               │ ✅       │ 有效期                          │
└──────────────────┴──────────────────────┴──────────┴─────────────────────────────────┘
```

### 11.2 术语表

| 术语               | 英文                       | 定义                                                         |
|--------------------|---------------------------|--------------------------------------------------------------|
| 支付报价            | PaymentOffer              | 收款方生成的支付要求描述                                       |
| 支付授权            | PaymentMandate            | 付款方签署的支付同意和链上授权                                  |
| 支付收据            | PaymentReceipt            | 促成方确认支付结果的凭据                                       |
| 访问证明            | AccessProof               | 支付成功后用于证明资源访问权的凭据                              |
| 支付退款            | PaymentRefund             | 收款方发起的退款请求                                           |
| 退款收据            | RefundReceipt             | 退款操作的结果确认                                             |
| 支付意图            | PaymentIntent             | 描述支付业务语义的标签联合类型                                  |
| 精确意图            | ExactIntent               | 支付精确金额的意图                                             |
| 计量意图            | MeteredIntent             | 按用量计费的单次请求意图，有上限额度，Seller 报告实际用量           |
| 通道意图            | ChannelIntent             | 基于状态通道的高频微支付意图                                    |
| 托管意图            | EscrowIntent              | 资金托管、评估通过/失败后全额释放或退还的意图                    |
| 订阅意图            | SubscriptionIntent        | 周期性扣款的意图                                               |
| 标签联合类型         | Tagged Union              | 通过 `kind` 字段区分的多态数据结构                             |
| 促成方              | Facilitator               | 中继支付操作的第三方服务                                       |
| 付款方              | Buyer / Payer             | 支付资金的一方 (可以是 AI Agent)                               |
| 收款方              | Seller / Payee            | 接收资金的一方 (可以是 AI Agent)                               |
| 凭证                | Credential                | 链上签名授权，证明付款方同意支付                                |
| 计量器              | Meter                     | 定义计量单位和单价的配置                                       |
| 条款绑定            | TermsBinding              | 将业务条款哈希编码到链上签名中的安全机制                        |
| Offer 哈希          | OfferHash                 | PaymentOffer 内容的 keccak256 哈希，用于防篡改绑定             |
| 争议期              | Dispute Period            | 通道关闭或托管交付完成后的链上挑战窗口                          |
| MIT                 | Merchant Initiated Transaction | 商户发起交易，无需持卡人在场，基于预先建立的 agreement     |
| 3DS                 | 3D Secure                 | 卡网络的持卡人认证协议，用于验证持卡人身份                      |
| MDES                | Mastercard Digital Enablement Service | Mastercard 网络代币化服务，将真实卡号替换为网络代币  |
| VTS                 | Visa Token Service        | Visa 网络代币化服务，将真实卡号替换为网络代币                    |
| PCI DSS             | Payment Card Industry Data Security Standard | 支付卡行业数据安全标准                      |
| CardTokenCred       | Card Token Credential     | 卡网络代币化凭证，APP/1 的第六种 PaymentCredential 类型          |
| CardRefundCred      | Card Refund Credential    | 卡网络退款凭证，基于原交易参考号发起原路退款                     |
| PayFac              | Payment Facilitator       | 支付聚合商，Facilitator 在卡网络中的对应角色                     |
| MPGS                | Mastercard Payment Gateway Services | Mastercard 支付网关服务，Facilitator 调用的卡网络 API |

### 11.3 参考标准

| 标准 / 提案          | 用途                                                           |
|---------------------|---------------------------------------------------------------|
| EIP-3009            | transferWithAuthorization — 无 gas 代币授权转账                 |
| EIP-2612            | ERC-20 Permit — approve 的签名替代方案                          |
| EIP-712             | 结构化数据签名 — 所有链上签名的基础                              |
| Uniswap Permit2     | 通用的代币授权管理协议 — 支持灵活的 permit 和 batch 操作         |
| CAIP-2              | 区块链标识格式 — `namespace:reference`                          |
| RFC 7519 (JWT)      | JSON Web Token — 访问令牌的编码格式                               |
| RFC 9110 (HTTP)     | HTTP 语义 — 402 Payment Required 状态码规范                     |
| EIP-1271            | 合约签名验证 — 智能合约钱包的签名验证标准                        |
| SIWE (EIP-4361)     | Sign-In with Ethereum — SiwxCred 的基础标准                     |

### 11.4 版本历史

| 版本          | 日期        | 变更说明                                          |
|---------------|------------|--------------------------------------------------|
| 1.0.0-draft   | 2026-05-12 | 初始草案：5 种意图、5 种凭证、退款协议、安全模型    |
| 1.1.0-draft   | 2026-05-14 | 新增 Mastercard 卡支付集成：CardTokenCred、CardRefundCred、卡支付场景、卡安全威胁模型 |
| 1.2.0-draft   | 2026-05-14 | 移除 mandateId/receiptId (offerId 统一为唯一业务键)；新增 X-APP-Offer Buyer 回传机制；完善退款协议 (PaymentRefund/RefundReceipt/RefundIntent)；新增 Facilitator 统一 API |
| 1.3.0-draft   | 2026-05-18 | 重构文档结构：新增 §4 AccessProof 访问证明；新增 §6.1–6.5 五种意图场景示例；退款协议独立为 §5；Facilitator API 独立为 §7；修正 §2.2 消息流方向；修复 PaymentReceipt 截断 |

---

> 本文档为设计提案，尚未经过正式评审。所有接口定义可能在评审过程中发生变更。
> 
> © 2026 AI Payment Research Group. 保留所有权利。