# x402 / MPP 问题分析与 APP/1 协议对比

> 日期: 2026 年 5 月
> 范围: x402 (Coinbase)、MPP (Stripe + Tempo)、APP/1 (本协议)
> 目的: 分析 x402/MPP 的结构性问题在 APP/1 中是否已解决

---

## 一、问题逐条对照

### 1. x402 的 11 个问题

#### 1.1 缺乏端到端原子性

x402 将结算拆为 verify + settle 两阶段，付款完成但服务未交付无法保证。

```
APP/1 状态: ⚠️ 部分解决

- 统一 /settle 接口同步阻塞，不存在两阶段问题
- 但 exact/metered 下仍存在"链上转账成功 ≠ 服务交付"的根本矛盾
- EscrowIntent 完全解决：资金锁定 → 交付 → Evaluator 判定 → 释放/退款
- 其他 intent 下靠退款机制事后补救（PaymentRefund）
```

#### 1.2 Facilitator 经济模型不可持续

x402 的 Facilitator 承担 gas 费无补偿，协议层没有任何收入机制。

```
APP/1 状态: ✅ 已解决

- 协议级 feeBps 字段，每笔结算 Facilitator 自动抽成
- 订阅场景每期 charge 都有 fee
- 卡支付走 PayFac 模式，标准手续费收入
- 经济学可持续
```

#### 1.3 微支付经济学不成立

x402 每请求上链，交易费超过服务价值（fee 占 200%）。

```
APP/1 状态: ✅ 已解决

- ChannelIntent：开/关通道各一次 gas，中间无限次微支付零 gas
- MeteredIntent：单次结算，不是每次 API 调用都上链
- AccessProof：付一次后后续免付
- exact 的微支付仍有 gas 成本，但 L2 gas 极低（$0.0001 级）
```

#### 1.4 实测延迟 50-110 秒

x402 每次支付都等链上确认，agent 工作流不可用。

```
APP/1 状态: ✅ 大幅改善

- Channel 模式：开通道后每次请求 = voucher 签名验证，毫秒级
- AccessProof 模式：付一次后后续请求零延迟
- 首次 settle：X Layer ~3-6 秒（可接受）
- 卡支付：授权 1-2 秒
```

#### 1.5 EIP-3009 代币锁定

x402 绑死 EIP-3009，排除 USDT/DAI。

```
APP/1 状态: ✅ 已解决

- 6 种凭证：eip3009 / permit2 / permit2-batch / channel-voucher / siwx / card-token
- Permit2 覆盖所有 ERC-20（含 USDT、DAI）
- card-token 覆盖法币
- 凭证与意图解耦，同一 intent 可选不同凭证
```

#### 1.6 跨链发现机制缺失

x402 的 402 响应只指定单一网络，无 discovery 机制。

```
APP/1 状态: ⚠️ 部分解决

- PaymentOffer 声明 network + signingHint.credentialTypes + cardPayment.supportedNetworks
- 比 x402 信息更丰富
- 但单个 Offer 仍然只声明一条链
- 多链支持需要返回多个 Offer（可行但不够优雅）
```

#### 1.7 计量计费处于"理论"状态

x402 的 upto scheme 标注 "theoretical"，不可用。

```
APP/1 状态: ✅ 已解决

- MeteredIntent 完整定义：ceiling（上限）+ meter（unit + unitPrice）
- 流程明确：Buyer 签 ceiling → Seller 执行 → 报实际用量 → 扣 min(actual, ceiling)
- Facilitator API 有对应 settle 接口
- 是一等公民，不是 theoretical
```

#### 1.8 SDK 实现漏洞 (GHSA-qr2g-p6q7-w82m)

x402 SDK 出现签名验证不当漏洞。

```
APP/1 状态: ⚠️ 同样风险

- 协议层设计了完整安全模型（威胁矩阵 + 防重放 + 防劫持 + fail-closed）
- 但 SDK 尚未实现，实现质量取决于工程实践
- 任何新协议的 SDK 都面临早期漏洞风险
```

#### 1.9 量子抗性缺失

x402 依赖 ECDSA/secp256k1，无 PQC 迁移路线图。

```
APP/1 状态: ❌ 同样缺失

- 同样依赖 secp256k1（EIP-3009 / Permit2 / EIP-712 都是）
- 但这是整个 EVM 生态的共性问题
- EVM 本身不支持 PQC，支付协议单独解决不了
- 可预留签名算法扩展位（CredentialKind 可扩展）
```

#### 1.10 交易量注水

x402 报告 1.4 亿笔，独立分析约一半为人造交易。

```
APP/1 状态: 不适用

- 尚未上线，无交易数据
- 不存在注水问题，也不存在真实采用
```

#### 1.11 v2 未触及核心结构性问题

x402 v2 只做了表层改进（模块化 SDK、多链），5 个核心问题未解决。

```
APP/1 对照:

| x402 未解决问题     | APP/1 状态          |
|---------------------|---------------------|
| 两阶段结算/原子性    | ⚠️ 单接口同步(Escrow解决) |
| Facilitator 经济模型 | ✅ feeBps 抽成       |
| EIP-3009 代币锁定    | ✅ 6 种凭证          |
| 计量计费             | ✅ MeteredIntent     |
| 量子抗性             | ❌ EVM 共性          |
```

---

### 2. MPP 的 7 个问题

#### 2.1 中心化与许可化

Tempo 链中心化验证者 + Stripe 做看门人。

```
APP/1 状态: ✅ 不存在

- 不绑定任何特定链（ChainRef 支持任意 CAIP-2 链）
- Facilitator 角色开放，任何人可以当
- 卡支付通过 Lithic/Marqeta 接入，不强制 Stripe
```

#### 2.2 "开放标准"锁定 Tempo 链

MPP 的 session 原语只在 Tempo 链上工作。

```
APP/1 状态: ✅ 不存在

- 所有 intent 不绑定特定链
- Channel 合约可部署到任意 EVM 链
- Subscription 合约同理
```

#### 2.3 商业利益冲突

Stripe 借开放标准自建收费轨道。

```
APP/1 状态: ✅ 不存在

- 协议中立，不绑定任何商业实体
```

#### 2.4 稳定币原生发行未落地

Tempo 上无主流稳定币原生发行，依赖 bridge。

```
APP/1 状态: ✅ 不存在

- 支持任意 EVM 链上的任意 ERC-20
- X Layer 上已有 USDC/USDT
- 且卡支付路径绕过稳定币依赖
```

#### 2.5 真实采用度低

MPP 自报约 31,000 笔 / $3,700。

```
APP/1 状态: ⚠️ 同样面临

- 尚未上线，零采用
- 但不存在夸大数据的问题
```

#### 2.6 协议设计未定型

Tempo CEO 承认"还在摸索"但已上线。

```
APP/1 状态: ⚠️ 同样存在

- 也处于设计阶段
- 但没有急着上 mainnet，可以充分迭代
```

#### 2.7 与 x402 共有的技术问题

每请求上链、charge intent 与 exact 功能等价、新生协议实现风险。

```
APP/1 状态: ✅ 大部分已解决

- 不强制每请求上链（Channel / AccessProof / Subscription）
- 5 种 intent 远超 "charge = exact" 的局限
- 实现风险共同面对
```

---

### 3. 三者共有的 4 个问题

#### 3.1 "Agent 自主支付"需求被过度放大

月度结算 + API key 是否更经济？

```
APP/1 状态: ✅ 已回应

- AccessProof: 付一次后持续免费访问 = "付费 + session"
- Subscription: 就是月度结算
- Channel: 链下积累，最后一次性结算
- 不强制每请求上链支付
```

#### 3.2 HTTP 402 缺退款/争议/CDN 兼容

402 躺了 28 年没人用，缺退款和争议处理。

```
APP/1 状态: ⚠️ 大部分已回应

✅ 退款: PaymentRefund + RefundReceipt + 4 种 RefundIntent
✅ 持续访问: AccessProof 解决 "付完后持续访问"
⚠️ 争议处理 (dispute): Escrow 有 Evaluator，其他 intent 没有
⚠️ CDN 兼容性: 未讨论
```

#### 3.3 标准碎片化

x402 / MPP / AP2 / ACP / APP 五套标准并存。

```
APP/1 状态: ⚠️ 客观存在

- APP/1 是第五个标准，加剧碎片化
- 但差异化明显（5 intent + 卡支付 + 退款 + Channel）
- 需要靠生态价值胜出，而非协议数量
```

#### 3.4 监管合规真空

M2M 支付无明确监管框架，PCI DSS 适用性不明。

```
APP/1 状态: ⚠️ 同样存在

- 卡支付路径走标准 PCI DSS 合规（部分缓解）
- 链上支付合规框架同样缺失
- 没有协议级 KYC/AML 设计
```

---

## 二、全景评分表

| # | 问题 | x402 | MPP | APP/1 | 说明 |
|---|---|---|---|---|---|
| 1.1 | 原子性 | ❌ | ❌ | ⚠️ | Escrow 解决,exact/metered 未完全解决 |
| 1.2 | Facilitator 经济模型 | ❌ | ✅ | ✅ | 协议级 feeBps |
| 1.3 | 微支付经济学 | ❌ | ⚠️ | ✅ | Channel 零 gas 微支付 |
| 1.4 | 延迟 | ❌ | ⚠️ | ✅ | Channel+AccessProof 毫秒级 |
| 1.5 | 代币兼容 | ❌ | ⚠️ | ✅ | 6 种凭证,覆盖所有 ERC-20 + 法币 |
| 1.6 | 跨链发现 | ❌ | ⚠️ | ⚠️ | 多 Offer 变通,不够优雅 |
| 1.7 | 计量计费 | ❌ | ⚠️ | ✅ | MeteredIntent 一等公民 |
| 1.8 | SDK 漏洞 | ❌ | ⚠️ | ⚠️ | 新协议共同面对的实现风险 |
| 1.9 | 量子抗性 | ❌ | ❌ | ❌ | EVM 生态共性,非协议层问题 |
| 1.10 | 数据注水 | ❌ | ⚠️ | N/A | 未上线 |
| 2.1 | 中心化 | ✅ | ❌ | ✅ | 不绑链,不绑商业实体 |
| 2.2 | 链锁定 | ✅ | ❌ | ✅ | 任意 EVM 链 |
| 2.3 | 商业利益冲突 | ✅ | ❌ | ✅ | 协议中立 |
| 2.4 | 稳定币发行 | ⚠️ | ❌ | ✅ | 任意 ERC-20 + 卡支付 |
| 3.1 | 需求过度放大 | ❌ | ⚠️ | ✅ | 不强制每请求上链 |
| 3.2 | 退款/争议 | ❌ | ❌ | ⚠️ | 退款有,dispute 无 |
| 3.3 | 标准碎片化 | ⚠️ | ⚠️ | ⚠️ | 第五个标准 |
| 3.4 | 监管合规 | ❌ | ⚠️ | ⚠️ | 卡支付部分缓解 |

**统计:**

| 协议 | ✅ 已解决 | ⚠️ 部分 | ❌ 未解决 |
|---|---|---|---|
| x402 | 3 | 1 | 14 |
| MPP | 1 | 9 | 8 |
| APP/1 | 11 | 6 | 1 |

---

## 三、APP/1 的核心优势

### 对比 x402

| 优势维度 | APP/1 | x402 |
|---|---|---|
| 业务表达力 | 5 种 intent (exact/metered/channel/escrow/subscription) | 仅 exact |
| 代币覆盖 | 6 种凭证,任意 ERC-20 + 法币 | 仅 EIP-3009 兼容代币 |
| 经济模型 | Facilitator 协议级抽成 | Facilitator 无收入 |
| 退款 | 4 种 RefundIntent + 3 种 RefundCredential | 无 |
| 微支付 | Channel 零 gas + AccessProof 免付 | 每请求上链,gas > 服务价值 |
| 延迟 | Channel 毫秒级,首次 3-6 秒 | 实测 50-110 秒 |
| 卡支付 | card-token (Mastercard/Visa) | 无 |
| Seller 状态 | 无状态 (Buyer 回传 Offer) | 需缓存 |
| 业务 ID | offerId 统一全生命周期 | txHash + nonce |

### 对比 MPP

| 优势维度 | APP/1 | MPP |
|---|---|---|
| 链中立 | 任意 EVM 链 | Session 绑死 Tempo |
| 商业中立 | 协议中立,无利益冲突 | Stripe 控制 |
| 担保托管 | EscrowIntent + Evaluator | 无 |
| 退款 | 完整退款协议 | 无 |
| 凭证多样性 | 6 种凭证 | 主要 Tempo 原生转账 |

---

## 四、APP/1 的核心不足

### 对比 x402

| 不足维度 | 说明 |
|---|---|
| 生态 | x402 有 Coinbase 背书 + LF 托管 + 多家集成；APP/1 零生态 |
| 复杂度 | x402 exact 5 分钟接入；APP/1 有 5×6=30 种组合,理解成本高 |
| 标准认可 | x402 社区认可度最高；APP/1 是第五个标准 |
| 学术验证 | x402 有 A402 论文、HN 讨论；APP/1 无外部验证 |
| exact 场景 | 只需固定金额付清时,x402 更简单,APP/1 的额外能力无价值 |

### 对比 MPP

| 不足维度 | 说明 |
|---|---|
| 分发网络 | MPP 有 Stripe 商户网络 + Visa/MC/OpenAI/Anthropic；APP/1 无 |
| Session 抽象 | MPP 的 session ("OAuth for money") 直觉性好；APP/1 的 Channel 功能等价但抽象不如 |
| 法币通道 | MPP 通过 Stripe 即开即用；APP/1 需自接 Lithic/Marqeta,门槛更高 |

### 三者共有

| 不足维度 | 说明 |
|---|---|
| exact 原子性 | 付了钱不给服务,协议层无保护 (Escrow 除外) |
| 量子抗性 | 依赖 secp256k1,EVM 生态共性问题 |
| 监管合规 | M2M 支付缺明确监管框架 |
| Dispute | 链上支付没有 chargeback 等价物 (Escrow 除外) |

---

## 五、APP/1 仍需解决的问题

### 5.1 跨链 Offer 不够优雅

当前单个 Offer 只声明一条链。Seller 支持 3 条链需要返回 3 个 Offer。

建议方向: Offer 加 `networks: ChainRef[]` 数组,一个 Offer 声明多链。

### 5.2 Dispute 机制缺失

除 Escrow 的 Evaluator 外,其他 intent 下"对扣款有争议"无协议级解决方案。
卡支付可走 chargeback,链上支付无等价物。

建议方向: 可选的轻量 dispute 流程,或引入保证金机制。

### 5.3 exact/metered 的原子性缺口

付了钱但 Seller 不给服务,协议层没有保护。

建议方向: 可选的轻量 escrow 模式 (自动超时退款),但会增加复杂度和 gas。

### 5.4 SDK 和工具链

协议设计完成 ≠ 可用。需要:
- Go / Java / TypeScript SDK
- Seller middleware (Express / Gin / Spring Boot)
- Buyer SDK (签名 + 凭证构造)
- Facilitator 参考实现
- 测试向量 (EIP-712 golden samples)

### 5.5 生态建设

技术再好没人用就是零。需要:
- 1-2 个真实落地场景 (如 OKX 内部 AI Agent 服务调用)
- 开源 + 开发者文档
- 与至少一个知名 AI 服务 (如 LLM provider) 联合验证

---

## 六、竞争策略建议

### 短期 (0-3 月)

```
- 内部 1-2 个真实场景落地,用数据证明协议可行
- 开源 SDK (Go/TS),接入复杂度降到 x402 同等水平
- 发布协议概述文档 + 完整规范
```

### 中期 (3-6 月)

```
- 对接 1-2 个外部 AI 服务 (LLM/搜索/生成)
- 发布 Seller middleware 插件 (Express/Gin)
- 卡支付通道打通 (Lithic/Marqeta)
- 发布安全审计报告
```

### 长期 (6-12 月)

```
- 靠多 intent + 卡支付 + 退款的差异化抢份额
- 与 x402 生态建 translator 互操作 (x402 Offer ↔ APP Offer)
- 推动 Facilitator 生态 (多个独立 Facilitator 竞争)
```

### 核心差异化叙事

```
x402 = "链上 Stripe" (单次付清,简单但功能少)
MPP  = "Stripe 自建轨道" (强分发,但锁定)
APP  = "支付协议的 USB-C" (统一接口,多种意图 × 多种凭证 × 多种轨道)
```

---

*本文档基于公开资料和内部协议设计分析。所有判断仅供技术选型参考。*
