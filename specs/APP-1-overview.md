# App Payment Protocol (APP/1) — 协议概述

> 一句话：**让 AI Agent 和 HTTP 服务之间能用链上稳定币或银行卡自动完成付费。**

---

## 1. 协议解决什么问题

Buyer（付款方）想调用 Seller（收款方）的付费 API 或服务。

当前的痛点：
- x402 / MPP 只支持"一种价格一次付清"，不支持订阅、通道、托管、按量等复杂场景
- 链上支付和卡支付是两套独立系统，无法统一
- 没有标准的退款协议
- 没有"付一次钱后持续免费访问"的标准 AccessProof

APP 协议的定位：

```
┌──────────────────────────────────────────────────┐
│              APP Payment Protocol                 │
│                                                    │
│  5 种业务意图 × 6 种支付凭证 = 统一协议            │
│                                                    │
│  意图层:  exact │ metered │ channel │ escrow │ sub │
│           ─────────────────────────────────────    │
│  凭证层:  EIP-3009 │ Permit2 │ Channel-Voucher   │
│           │ Permit2-Batch │ SIWx │ Card-Token     │
│                                                    │
│  结算轨道: 链上 ERC-20 ─┐                          │
│                          ├─ Facilitator 路由       │
│           卡网络 MC/Visa ─┘                        │
└──────────────────────────────────────────────────┘
```

---

## 2. 核心流程（一张图）

```
Buyer                       Seller                    Facilitator          链上/卡网络
  │                           │                           │                    │
  │── GET /api/data ─────────►│                           │                    │
  │                           │                           │                    │
  │◄── 402 + PaymentOffer ───│                           │                    │
  │   (意图:exact/$5,         │                           │                    │
  │    接受:eip3009/card-token)│                           │                    │
  │                           │                           │                    │
  │  Buyer 选择支付方式,签名   │                           │                    │
  │                           │                           │                    │
  │── Mandate + Offer ───────►│── 转发(Offer+Mandate) ──►│                    │
  │  (X-APP-Mandate header)   │                           │                    │
  │  (X-APP-Offer header)     │                           │── 验证 offerHash   │
  │                           │                           │── 执行结算 ────────►│
  │                           │                           │◄── 确认 ───────────│
  │                           │◄── Receipt ──────────────│                    │
  │◄── 200 + 业务数据 ────────│                           │                    │
  │   (X-APP-Receipt header)  │                           │                    │
  │                           │                           │                    │
  │   ... 后续访问（免付费）...│                           │                    │
  │── GET + AccessProof ─────►│── 验证 ──► 放行           │                    │
  │◄── 200 + 数据 ───────────│                           │                    │
```

**关键角色：**

| 角色 | 做什么 | 不做什么 |
|---|---|---|
| **Buyer** | 签名授权付款 | 不直接上链（Facilitator 代劳） |
| **Seller** | 生成报价、转发请求、验证访问 | 不缓存 Offer（Buyer 回传） |
| **Facilitator** | 验签、上链/调卡、收手续费 | 不判断业务交付、不推送 webhook |

---

## 3. 五种支付意图

### 3.1 Exact — 精确支付

**场景：** 一次 API 调用，固定价格 $1。

```
Buyer → 402($1) → 签名 → 链上转 $1 → 200 + 数据
```

### 3.2 Metered — 计量支付

**场景：** 调 LLM API，不知道会花多少钱。Buyer 签一个上限（ceiling），按实际用量扣。

```
Buyer → 402(ceiling=$5) → 签名 → Seller 执行(用了$0.45) → 链上扣 $0.45 → 200
```

### 3.3 Channel — 通道支付

**场景：** 高频微支付。开一个通道，充 $10 押金。每次请求 Buyer 签一个递增的 voucher。最后 Seller 用最新 voucher 关闭通道结算。

```
Buyer → 充 $10 开通道 → 每次请求带 voucher(累计$0.01, $0.02, ...) → 最后关通道结算
```

### 3.4 Escrow — 托管支付

**场景：** Agent A 委托 Agent B 做一项任务，$100 锁到合约。Evaluator 判定通过→全额释放给 B；失败→全额退给 A。

```
Buyer → 锁 $100 → Seller 交付 → Evaluator 通过 → $100 给 Seller
                                  Evaluator 失败 → $100 退 Buyer
```

### 3.5 Subscription — 订阅支付

**场景：** 月付 $10 的 Pro API，共 12 期。Buyer 一次签 Permit2 授权，Seller 每月调 Facilitator 扣款。

```
Buyer → 签 Permit2(12期×$10) → 创建订阅 → 首期扣 $10
Month 2: Seller → Facilitator → charge $10
...
Month 12: 最后一期 → 订阅完成
```

---

## 4. 两种支付轨道

Buyer 选择用链上还是卡支付——**意图相同，凭证不同**。

```
PaymentOffer (intent: exact, $5)
  │
  ├── Buyer 选 eip3009     → 链上 ERC-20 转账     → onchain receipt
  │
  └── Buyer 选 card-token  → Mastercard MIT 扣款  → cardSettlement receipt
```

Seller 不需要知道 Buyer 用哪种方式。

| 维度 | 链上 (ERC-20) | 卡网络 (Mastercard/Visa) |
|---|---|---|
| 适用资产 | USDC / USDT / 任何 ERC-20 | 法币（USD/EUR/...） |
| 结算速度 | 秒级（链上确认） | 秒级（授权）+ T+1 清算 |
| 微支付 | ✅ L2 gas 极低 | ❌ 卡网络有最低金额 |
| 需要钱包 | ✅ | ❌ 绑卡即可 |
| 退款 | 链上退 | 卡网络退 |
| 合规成本 | 低 | 高（PCI DSS） |

---

## 5. 退款

Seller 主动发起退款（本版本不支持 Buyer 申请退款）。

四种退款意图：

| 意图 | 说明 | 示例 |
|---|---|---|
| **full** | 全额退 | 服务完全不可用 |
| **partial** | 退部分金额 | 服务质量问题，退一半 |
| **prorated** | 按比例退 | 订阅用了 3 个月退 9 个月的钱 |
| **compensation** | 补偿（可超额） | Seller 主动多退一些作为赔偿 |

退款也走 Facilitator 统一接口：

```
Seller → POST /offers/{offerId}/refund → Facilitator → 链上退/卡退 → RefundReceipt
```

---

## 6. 付完钱后怎么访问（AccessProof）

付款成功后，Buyer 后续请求不用再付钱，用 **AccessProof** 证明"我付过了"。

三种方式：

| 方式 | 原理 | 适用场景 |
|---|---|---|
| **subscription-id** | Buyer 签名 + Seller 查链上订阅状态 | 订阅 |
| **channel-id** | Buyer 签 voucher + Seller 验签 | 通道 |
| **siwx** | Buyer 签 CAIP-122 消息 + Seller 查本地 DB | 单次/计量/托管 |

关键：**AccessProof 由 Buyer 钱包签名生成，不经过 Facilitator。**

```
Buyer 每次请求:
  X-APP-Access: base64({ kind: "siwx", proof: { message, signature } })

Seller 验证:
  1. ecrecover → 得到 Buyer 地址
  2. 查本地/链上 → 确认付过
  3. 放行
```

---

## 7. Facilitator API（统一入口）

所有操作走 offerId 一个键。

```
POST /api/v1/pay/settle                          ← 通用结算（Seller 提交 Offer + Mandate）

GET  /api/v1/pay/offers/{offerId}                ← 查状态
POST /api/v1/pay/offers/{offerId}/charge         ← 订阅周期扣款
POST /api/v1/pay/offers/{offerId}/cancel         ← 取消（订阅/通道/托管）
POST /api/v1/pay/offers/{offerId}/close          ← 关通道
POST /api/v1/pay/offers/{offerId}/release        ← 释放托管
POST /api/v1/pay/offers/{offerId}/refund         ← 退款
GET  /api/v1/pay/offers/{offerId}/charges        ← 扣款历史
GET  /api/v1/pay/offers/{offerId}/refunds        ← 退款历史
```

settle 接口根据 `offer.intent.kind` 内部路由：

```
Facilitator 收到 (offer, mandate):
  1. 验证 keccak256(offer) == mandate.offerRef.offerHash
  2. 读 offer.intent.kind → exact / metered / channel / escrow / subscription
  3. 读 mandate.credential.kind → eip3009 / permit2 / card-token / ...
  4. (intent, credential) 组合路由到对应 handler
  5. 执行结算（链上 or 卡网络）
  6. 返回 receipt
```

---

## 8. 与 x402 / MPP 的核心差异

| 维度 | APP/1 (本协议) | x402 V2 | MPP |
|---|---|---|---|
| 支付意图 | 5 种 tagged union | 扁平 scheme 字段 | 扁平 scheme 字段 |
| 卡网络支付 | ✅ card-token | ❌ 仅链上 | ❌ 仅链上 |
| 退款 | ✅ 协议级原语 | ❌ 无 | ❌ 无 |
| 持续访问 | ✅ AccessProof 3 种 | ❌ 仅 bearer token | ❌ session-based |
| 订阅 | ✅ SubscriptionIntent | ❌ 无 | ❌ 无 |
| 通道/微支付 | ✅ ChannelIntent | ❌ 无 | ⚠️ 基础 |
| 托管 | ✅ EscrowIntent | ❌ 无 | ❌ 无 |
| 意图-凭证解耦 | ✅ 独立 tagged union | ❌ 耦合 | ❌ 耦合 |
| Seller 无状态 | ✅ Buyer 回传 Offer | ⚠️ 需缓存 | ⚠️ 需缓存 |
| 统一业务 ID | ✅ offerId 唯一键 | ❌ txHash + nonce | ❌ 无 |

---

## 9. 协议对象一览

```
PaymentOffer       Seller 生成的报价（含 intent + signingHint）
PaymentMandate     Buyer 签名的支付授权（含 credential）
PaymentReceipt     Facilitator 返回的结算结果
AccessProof        Buyer 构造的访问证明（付完后免付访问）
PaymentRefund      Seller 发起的退款授权
RefundReceipt      退款执行结果
```

全部用 **offerId** 关联：

```
offerId (Seller 生成) ────────────────────────────
  │                                                │
  ├── PaymentOffer.offerId                         │
  ├── PaymentMandate.offerRef.offerId              │
  ├── PaymentReceipt.offerId                       │
  ├── AccessProof.offerId                          │
  ├── PaymentRefund.offerId                        │
  └── RefundReceipt.offerId                        │
                                                   │
  Facilitator 所有 API: /offers/{offerId}/...  ────┘
```

---

## 10. HTTP Header 速查

| Header | 方向 | 内容 |
|---|---|---|
| `X-APP-Offer` | Buyer → Seller | Buyer 回传 Seller 原始 Offer (base64) |
| `X-APP-Mandate` | Buyer → Seller | Buyer 签名授权 (base64) |
| `X-APP-Receipt` | Seller → Buyer | 结算结果 (base64) |
| `X-APP-Access` | Buyer → Seller | 访问证明 (base64) |

Seller 不缓存 Offer。Buyer 回传 Offer + Mandate，Seller 直接转发给 Facilitator。

---

## 11. 快速接入指南

### Seller（收款方）5 步接入

```
1. 在 Facilitator 注册，获得 API Key
2. 在 HTTP middleware 中：
   - 无 X-APP-Mandate → 生成 PaymentOffer → 返回 402
   - 有 X-APP-Mandate → 从 X-APP-Offer 解码 Offer → 调 Facilitator /settle
3. 结算成功 → 放行业务逻辑 → 200 + X-APP-Receipt
4. 后续请求验证 X-APP-Access (AccessProof)
5. 需要退款时调 /offers/{offerId}/refund
```

### Buyer（付款方）5 步接入

```
1. 收到 402 + PaymentOffer
2. 读取 offer.intent.kind 和 offer.signingHint
3. 选择凭证类型 (eip3009 / card-token / ...)，用钱包签名
4. 构造 PaymentMandate → 连同原始 Offer → 重新请求
5. 收到 200 + Receipt → 后续用 AccessProof 免付访问
```

---

> **完整规范**：详细的 TypeScript 接口定义、安全模型、EIP-712 签名规范等，
> 请参阅 [App_Payment_Protocol_Intent_Model.md](./App_Payment_Protocol_Intent_Model.md)（2595 行）。
