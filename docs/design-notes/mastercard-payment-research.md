# Mastercard 支付集成研究报告

> 研究目的：为 AI Agent 支付协议（Agent-to-Agent / HTTP-Service 支付场景）评估 Mastercard 作为支付通道的技术能力
> 
> 数据来源：Mastercard Developer Portal (developer.mastercard.com)、MPGS 官方集成文档 (test-gateway.mastercard.com)、Mastercard Newsroom、行业资讯
> 
> 研究时间：2025年

---

## 目录

1. [Mastercard 支付网络概述](#1-mastercard-支付网络概述)
2. [Mastercard Payment Gateway Services (MPGS) API](#2-mastercard-payment-gateway-services-mpgs-api)
3. [集成方式对比](#3-集成方式对比)
4. [交易类型与订单生命周期](#4-交易类型与订单生命周期)
5. [代币化（Tokenization）](#5-代币化tokenization)
6. [网络代币化（Network Tokenization / MDES）](#6-网络代币化network-tokenization--mdes)
7. [3D Secure (3DS) 认证](#7-3d-secure-3ds-认证)
8. [存储凭证与循环付款（Stored Credentials & Recurring Payments）](#8-存储凭证与循环付款stored-credentials--recurring-payments)
9. [Mastercard Send（推送支付）](#9-mastercard-send推送支付)
10. [Payment Facilitator（支付聚合商）模式](#10-payment-facilitator支付聚合商模式)
11. [PCI DSS 合规要求](#11-pci-dss-合规要求)
12. [Mastercard Agent Pay / AI 商务计划](#12-mastercard-agent-pay--ai-商务计划)
13. [核心概念：收单、发卡、授权、清算、退单](#13-核心概念收单发卡授权清算退单)
14. [对 AI Agent 支付协议的适配性分析](#14-对-ai-agent-支付协议的适配性分析)
15. [关键 API 端点与接口规格](#15-关键-api-端点与接口规格)
16. [参考资料](#16-参考资料)

---

## 1. Mastercard 支付网络概述

### 1.1 网络架构

Mastercard 运营全球最大的电子支付网络之一，连接以下关键参与者：

```
持卡人(Cardholder) ←→ 发卡行(Issuer) ←→ Mastercard网络 ←→ 收单行(Acquirer) ←→ 商户(Merchant)
```

- **发卡行 (Issuer)**：向持卡人发行 Mastercard 品牌卡片的银行
- **收单行 (Acquirer)**：与商户签约、处理商户交易的银行/机构
- **Mastercard 网络**：连接发卡行和收单行的交换网络（VisaNet 的对标）
- **支付服务商 (PSP)**：在收单行与商户之间提供技术接入服务的中间商

### 1.2 Mastercard 开发者平台

Mastercard 通过 `developer.mastercard.com` 提供全面的 API 生态系统，主要产品线包括：

| 产品 | 用途 | 开发者门户路径 |
|------|------|---------------|
| MPGS (Payment Gateway Services) | 在线收单/支付网关 | `/mastercard-payment-gateway-services/` |
| MDES (Digital Enablement Service) | 代币化服务 | `/mdes-digital-enablement/` |
| Mastercard Send | 推送付款（P2P/退款） | `/mastercard-send-person-to-person/` |
| Mastercard Identity Check | 3DS 身份验证 | 集成在 MPGS 内 |
| Click to Pay | 在线结账标准化 | `/src-click-to-pay/` |

---

## 2. Mastercard Payment Gateway Services (MPGS) API

### 2.1 概述

MPGS 是 Mastercard 提供的全功能在线支付网关，提供：

- 支付页面托管（减少 PCI 范围）
- RESTful API 直接集成
- 多种支付方式（信用卡、借记卡、Apple Pay、Google Pay、PayPal、SEPA 等）
- 欺诈检测与防护
- 代币化
- 3D Secure 认证
- 批量处理

### 2.2 API 基础架构

**API 端点格式：**
```
https://{gateway-host}/api/rest/version/{version}/merchant/{merchant_ID}/order/{order_ID}/transaction/{transaction_ID}
```

- 当前最新 API 版本：**v100**（向后兼容多个历史版本 v78-v85 等）
- 协议：REST-JSON 和 NVP（Name-Value Pair）
- 认证方式：密码认证 或 SSL 证书认证

**API 操作分组（从官方 API Reference 获取）：**

| 操作组 | 包含操作 | 说明 |
|--------|---------|------|
| Agreement | Retrieve Agreement | 协议管理 |
| Authentication | Authenticate Payer | 3DS 认证 |
| Batch | Close Batch | 批量操作 |
| Browser Payment | Confirm | 浏览器支付 |
| Gateway | Check Gateway | 网关状态检查 |
| Hosted Checkout | Initiate Checkout | 托管结账 |
| Payment Plan | Plan Offers Inquiry | 分期计划 |
| Risk | Create/Update Risk Assessment | 风控评估 |
| Session | Create Session | 会话管理 |
| Tokenization | Create/Update Browser Payment Token | 代币化 |
| Transaction | Authorize | 核心交易操作 |
| Wallet | Open Wallet | 钱包支付 |

### 2.3 必要前提

集成 MPGS 需要：
1. 与支付服务商（PSP）签约获取商户账户
2. PSP 提供测试商户 ID（带 "TEST" 前缀）
3. 确定支付方式（信用卡、借记卡、移动钱包等）
4. 选择集成方式
5. 选择认证方式（密码或证书）

---

## 3. 集成方式对比

MPGS 提供四种主要集成方式，适用于不同场景：

### 3.1 对比表

| 特性 | Hosted Checkout | Hosted Session | Direct Payment | Hosted Batch |
|------|----------------|----------------|----------------|--------------|
| **PCI 范围** | SAQ-A | SAQ-A | SAQ-D | SAQ-D |
| **API 使用** | REST + Checkout JS | REST + Session JS | 纯 REST API | 文件批量上传 |
| **开发工作量** | 最低 | 中等 | 中等 | 中等 |
| **UI 控制** | 有限（预设 UI） | 完全自定义 | 完全自定义 | 无 UI |
| **支付方式支持** | 单一集成覆盖所有 | 需为不同方式定制 | 完全灵活 | 批量操作 |
| **适合场景** | 快速部署 | 自定义结账体验 | 复杂场景 | 大批量处理 |

### 3.2 对 AI Agent 场景的关键选择

**Direct Payment 是最适合 Agent 支付的集成方式**，因为：
- 纯 REST API，无需浏览器交互
- 完全控制支付流程
- 支持服务端到服务端通信（S2S）
- 可以处理代币化凭证的无人值守支付

**Hosted Checkout/Session 不适合 Agent 场景**，因为：
- 需要浏览器环境渲染支付页面
- 需要人工交互输入支付信息

### 3.3 Mobile SDK

MPGS 还提供：
- Android SDK（原生、React Native、Flutter）
- iOS SDK（原生、React Native、Flutter）
- 支持 Apple Pay 和 Google Pay 集成
- 支持 3D Secure 移动端集成

---

## 4. 交易类型与订单生命周期

### 4.1 交易分类

MPGS 支持的交易类型按用途分为四组：

**初始交易（Initial）**- 创建新订单：
- `INITIATE_AUTHENTICATION` - 发起 3DS 认证
- `AUTHORIZE` - 预授权（冻结资金）
- `DISBURSEMENT` - 付款
- `PAY` - 直接支付（授权+扣款一步完成）
- `VERIFY` - 验证（不扣款，验证卡片有效性）

**独立交易（Standalone）**- 不关联现有订单：
- `STANDALONE CAPTURE` - 独立扣款
- `STANDALONE REFUND` - 独立退款

**后续交易（Subsequent）**- 在现有订单上操作：
- `CAPTURE` - 扣款（基于之前的 AUTHORIZE）
- `REFUND` - 退款
- `VOID` - 撤销
- `UPDATE AUTHORIZATION` - 更新授权（延长有效期）

### 4.2 典型订单生命周期

```
场景 1: 即时支付（数字商品）
  PAY → 完成

场景 2: 延迟扣款（实物商品）
  AUTHORIZE → [发货] → CAPTURE → [可能] REFUND

场景 3: 验证后订阅
  VERIFY → [建立协议] → 定期 MIT PAY

场景 4: 预授权延长
  AUTHORIZE → UPDATE AUTHORIZATION → CAPTURE

场景 5: 退款
  PAY/CAPTURE → REFUND（全额/部分）
```

### 4.3 持卡人发起 vs 商户发起交易

这是 AI Agent 支付场景中的**关键概念**：

- **CIT (Cardholder-Initiated Transaction)**：持卡人主动参与的交易，需要实时交互
- **MIT (Merchant-Initiated Transaction)**：商户发起的交易，不需持卡人实时参与

**MIT 适用场景（与 Agent 支付直接相关）：**
- 循环付款（订阅）
- 分期付款
- 延迟扣款
- 无固定金额/频率的扣款（Unscheduled）
- 重提交失败交易

**MIT 要求：**
1. 初始 CIT 时获得持卡人同意（`storedOnFile=TO_BE_STORED`）
2. 建立协议（Agreement）并记录 `agreement.id`
3. 后续 MIT 使用 `transaction.source=MERCHANT`，`storedOnFile=STORED`
4. 提供 `referenceOrderId` 或 `agreement.id` 关联到初始交易

---

## 5. 代币化（Tokenization）

### 5.1 网关代币化（Gateway Tokenization）

MPGS 提供网关级别的代币化，将真实卡号（FPAN）替换为代币：

**代币创建：**
```
PUT /api/rest/version/{version}/merchant/{merchant_ID}/token/{token_ID}
```

**核心操作：**
- `CREATE OR UPDATE TOKEN` - 创建/更新代币
- `RETRIEVE TOKEN` - 检索代币信息
- `SEARCH TOKENS` - 搜索代币
- `DELETE TOKEN` - 删除代币
- `TOKENIZE` - 将支付信息代币化

**代币特性：**
- 代币可替代真实卡号用于后续交易
- 支持多种生成策略（如 Preserve 6.4、Acquirer 等）
- 代币与商户绑定，不可跨商户使用
- 支持 PayPal Billing Agreement ID 代币化

### 5.2 代币维护服务（Token Maintenance Service）

专为循环付款设计的自动代币更新服务：

- 使用 **Account Updater** 功能自动保持代币对应卡片信息最新
- 自动检测卡号变更、过期日期变更
- 卡号变更时：
  - 直接更新代币（如配置允许）
  - 或创建替换代币（replacement token）并链接到旧代币
- 发卡行标记为无效的卡片→代币被标记为 INVALID
- 支持手动触发账户更新查询

**与 Agent 支付的关系：**
代币维护服务对于无人值守的定期扣款至关重要。AI Agent 可以使用代币进行支付，而无需每次都获取真实卡号。

### 5.3 替换代币（Replacement Token）

当 Account Updater 返回新卡号，但代币配置不允许直接更新时：
1. 网关创建新代币（包含新 FPAN）
2. 新代币通过 `replacementToken` 字段链接到旧代币
3. 商户需使用新代币进行后续交易

---

## 6. 网络代币化（Network Tokenization / MDES）

### 6.1 MDES 概述

**Mastercard Digital Enablement Service (MDES)** 是 Mastercard 的网络级代币化平台：

- 在卡组织层面将 FPAN 替换为网络代币（Network Token / Token PAN）
- 为每笔交易生成唯一的密钥（Cryptogram）
- 提高交易安全性和授权成功率
- 支持跨渠道使用（在线、移动、IoT）

### 6.2 网关代币 + 网络代币的联合使用

MPGS 支持作为 **Token Requestor** 代表商户使用网络代币化：

**工作流程：**
```
商户请求网关代币 → MPGS 同时向 MDES/VTS/AETS 请求网络代币 → 返回网关代币给商户
                                                          → 内部存储网络代币
```

**关键特性：**
- 商户始终使用网关代币，MPGS 内部决定使用网络代币或 FPAN
- 网络代币创建是异步的
- 删除网关代币会自动删除对应的网络代币
- 发卡行更新卡片时，网络代币无需更新（由卡组织管理）
- 支持 3DS 认证（API v54+）

**支持的网络代币化方案：**

| 方案 | 卡组织 | 说明 |
|------|--------|------|
| MDES | Mastercard | Mastercard Digital Enablement Service |
| VTS | Visa | Visa Token Service |
| AETS | American Express | Amex Token Service |

**交易响应关键字段：**

| 字段 | 说明 |
|------|------|
| `sourceOfFunds.type = SCHEME_TOKEN` | 表示使用了网络代币 |
| `sourceOfFunds.provided.card.deviceSpecificNumber` | 网络代币 PAN |
| `sourceOfFunds.provided.card.deviceSpecificExpiry` | 网络代币过期日期 |
| `sourceOfFunds.provided.card.paymentAccountReference` | PAR，关联 FPAN 与所有网络代币的唯一标识 |
| `sourceOfFunds.provided.card.number` | 掩码后的真实 FPAN |

### 6.3 与 AI Agent 支付的适配

网络代币化对 Agent 支付场景有重大意义：
- **安全性提升**：Agent 无需接触真实卡号
- **域限制**：网络代币绑定特定商户/域，降低泄露风险
- **自动更新**：卡片变更由网络代币服务自动处理
- **更高授权率**：发卡行对网络代币的授权率通常高于 FPAN

---

## 7. 3D Secure (3DS) 认证

### 7.1 概述

3D Secure 是 Mastercard Identity Check（原 SecureCode）的基础协议：

- 当前标准：**3DS2（EMV 3D Secure 2.2.0）**
- 目的：在线交易时验证持卡人身份
- 提供责任转移（Liability Shift）：通过 3DS 的交易，欺诈责任从商户转移到发卡行

### 7.2 3DS 认证流程

**三步流程：**

```
Step 1: INITIATE AUTHENTICATION
  → 检查卡片是否支持 3DS
  → 返回 AUTHENTICATION_AVAILABLE 或 AUTHENTICATION_NOT_SUPPORTED

Step 2: AUTHENTICATE PAYER
  → 提交持卡人/设备/交易信息
  → 发卡行ACS决定：
    a) 无摩擦认证（Frictionless）→ 直接成功
    b) 挑战认证（Challenge）→ 需要持卡人互动

Step 3: 使用认证结果进行支付
  → AUTHORIZE 或 PAY，包含 authentication.transactionId
```

### 7.3 认证状态值

| 状态 | 说明 |
|------|------|
| `AUTHENTICATION_SUCCESSFUL` | 认证成功 |
| `AUTHENTICATION_ATTEMPTED` | 尝试认证，获得证明 |
| `AUTHENTICATION_FAILED` | 认证失败，不应继续 |
| `AUTHENTICATION_PENDING` | 等待挑战完成 |
| `AUTHENTICATION_REJECTED` | 发卡行拒绝，不应尝试授权 |
| `AUTHENTICATION_UNAVAILABLE` | 技术原因无法认证 |
| `AUTHENTICATION_NOT_SUPPORTED` | 该支付方式不支持认证 |

### 7.4 3DS AUTHENTICATE PAYER 请求示例

```json
{
  "sourceOfFunds": {
    "provided": {
      "card": {
        "number": "{{fpan}}",
        "expiry": { "month": "{{expMonth}}", "year": "{{expYear}}" }
      }
    }
  },
  "order": { "amount": "100", "currency": "{{currency}}" },
  "authentication": {
    "redirectResponseUrl": "https://merchant.example.com/3ds-callback"
  },
  "device": {
    "browser": "MOZILLA",
    "browserDetails": {
      "3DSecureChallengeWindowSize": "FULL_SCREEN",
      "acceptHeaders": "application/json",
      "colorDepth": 24,
      "javaEnabled": true,
      "language": "en-US",
      "screenHeight": 640,
      "screenWidth": 480,
      "timeZone": 273
    },
    "ipAddress": "127.0.0.1"
  },
  "apiOperation": "AUTHENTICATE_PAYER"
}
```

### 7.5 对 AI Agent 场景的影响

**关键挑战：3DS 需要持卡人互动**

3DS 认证（特别是 Challenge Flow）要求持卡人通过浏览器或 App 进行身份验证。这对 Agent 自动化支付构成障碍。

**可能的解决方案：**
1. **使用 MIT（商户发起交易）**：初始 CIT 完成 3DS 后，后续 MIT 不需要 3DS
2. **SCA 豁免**：某些低风险交易可以申请 SCA（Strong Customer Authentication）豁免
3. **3RI（3DS Requestor Initiated）**：EMV 3DS 2.x 支持非支付认证和商户发起的认证请求
4. **委托认证（Delegated Authentication）**：发卡行将认证权委托给商户或钱包提供商
5. **Decoupled Authentication**：认证可以与支付分离，允许持卡人在不同时间/渠道完成认证

---

## 8. 存储凭证与循环付款（Stored Credentials & Recurring Payments）

### 8.1 Credential on File (CoF) 框架

卡组织要求商户在使用存储的支付凭证时遵守特定标准：

**关键字段：**
- `sourceOfFunds.provided.card.storedOnFile`：
  - `TO_BE_STORED` - 初始交易，准备存储凭证
  - `STORED` - 后续交易，使用已存储的凭证
  - 不设置 - 一次性交易

**协议管理字段：**
- `agreement.id` - 商户与持卡人间协议的唯一标识
- `transaction.source` - `INTERNET`（CIT）或 `MERCHANT`（MIT）
- `referenceOrderId` - 引用初始 CIT 的订单 ID

### 8.2 循环付款实现

**初始 CIT（获取授权）：**
```json
{
  "order.id": "OD12345",
  "transaction.id": "TRAN 1",
  "agreement.id": "AGR 1",
  "sourceOfFunds.type": "CARD",
  "sourceOfFunds.provided.card.storedOnFile": "TO_BE_STORED",
  "transaction.source": "INTERNET"
}
```

**后续 MIT（自动扣款）：**
```json
{
  "order.id": "OD45678",
  "transaction.id": "TRAN 2",
  "agreement.id": "AGR 1",
  "sourceOfFunds.type": "CARD",
  "sourceOfFunds.provided.card.storedOnFile": "STORED",
  "transaction.source": "MERCHANT",
  "referenceOrderId": "OD12345"
}
```

### 8.3 MIT 的类型

| 类型 | 说明 | 使用场景 |
|------|------|---------|
| Recurring | 固定金额、固定频率 | 月度订阅 |
| Installment | 固定金额、固定次数 | 分期付款 |
| Unscheduled | 金额/频率不固定 | 按需扣款 |
| Industry Practice | 行业惯例 | 延迟扣款、无出席（No-show）|
| Resubmission | 重提交 | 重试失败交易 |

### 8.4 交易链路跟踪

Mastercard 要求所有关联交易通过以下标识进行链接（优先级从高到低）：
1. `agreement.id` - 优先使用
2. `referenceOrderId` - 引用前一笔订单
3. `transaction.acquirer.traceid` (Trace ID/Scheme Transaction ID) - 仅在前两者不可用时使用

### 8.5 与 Agent 支付的适配

**MIT 机制是 Agent 支付的核心能力：**
- 一次授权，Agent 可自动执行后续支付
- 支持 Unscheduled MIT：Agent 可以按需发起不固定金额的支付
- 代币化 + MIT = Agent 安全自动支付

---

## 9. Mastercard Send（推送支付）

### 9.1 概述

Mastercard Send 是 Mastercard 的推送支付平台，支持将资金推送到 Mastercard 和非 Mastercard 卡/账户：

**使用场景：**
- P2P 转账
- 商户退款/赔付
- 工资发放
- 保险赔付
- 政府补贴发放

### 9.2 API 架构

Mastercard Send API 通过 `developer.mastercard.com/mastercard-send-person-to-person/` 提供文档。

**关键特性：**
- 支持实时或近实时到账
- 支持跨境转账
- 通过收单行接入 Mastercard 网络
- API 采用 RESTful 架构

### 9.3 对 Agent 支付的意义

Mastercard Send 可用于：
- **Agent 退款**：买方 Agent 请求退款时，卖方 Agent 可通过 Mastercard Send 推送退款
- **Agent 间结算**：在 Agent-to-Agent 支付场景中作为资金转移通道
- **服务付费**：AI 服务提供商向 Agent 付费获取服务结果

---

## 10. Payment Facilitator（支付聚合商）模式

### 10.1 概述

Payment Facilitator（PayFac/PF）是在 AI Agent 支付生态系统中扮演核心角色的模式：

**定义：** Payment Facilitator 是一个注册的实体，它：
- 与收单行签约成为主商户（Master Merchant）
- 代表其子商户（Sub-Merchant）处理支付
- 管理子商户的入驻（Onboarding）
- 负责 KYC、合规、风控

### 10.2 在 MPGS 中的实现

MPGS 支持 Marketplace/PayFac 模式：

**Visa Marketplace Mandate 支持：**
- 识别平台上不同国家零售商的交易
- 适用于所有集成方式
- 支持 AUTHORIZE、PAY、CAPTURE、REFUND、VERIFY 操作

**关键数据字段：**
- 子商户标识（Sub-Merchant ID）
- 子商户所在国家
- 平台商户代码（MCC）

### 10.3 AI Agent 支付中的 PayFac 角色

```
买方 Agent → Facilitator (PayFac) → 卖方 Agent/服务
     ↓              ↓                    ↓
  代币化支付     支付路由/清算          接收资金
  凭证           风控/合规              
```

PayFac 在 Agent 支付中可以：
1. 作为信任中介，管理 Agent 的支付能力
2. 负责 PCI DSS 合规
3. 管理子商户（Agent 服务提供者）的入驻
4. 处理退款和争议
5. 提供标准化的支付 API 给 Agent

---

## 11. PCI DSS 合规要求

### 11.1 合规级别

根据集成方式不同，PCI DSS 合规要求不同：

| 集成方式 | PCI 范围 | 自评问卷 | 说明 |
|---------|---------|---------|------|
| Hosted Checkout | 最小 | SAQ-A | 不接触卡数据 |
| Hosted Session | 最小 | SAQ-A | 不接触卡数据 |
| Direct Payment | 最大 | SAQ-D | 直接处理卡数据 |
| 代币化后的 MIT | 大幅降低 | 视情况 | 仅处理代币 |

### 11.2 对 Agent 支付的合规建议

**最佳实践：**
1. **Agent 不应直接持有卡号**：使用代币化
2. **通过 PayFac 隔离 PCI 范围**：Agent 只与 PayFac API 交互
3. **初始授权由人工完成**：在安全环境中完成 CIT
4. **后续支付使用代币 + MIT**：Agent 只使用代币标识

---

## 12. Mastercard Agent Pay / AI 商务计划

### 12.1 Agent Pay 概述

Mastercard 在 2025 年 CES（国际消费电子展）上宣布了 **Agent Pay** 计划，这是行业内首个专为 AI 代理商务设计的支付解决方案。

**核心理念：**
- 让 AI 购物代理（Shopping Agent）能够代表消费者进行购物和支付
- 利用 Mastercard 的代币化和身份验证能力确保安全
- 建立消费者对 AI 代理支付的信任机制

### 12.2 Agent Pay 技术架构（基于公开信息推断）

```
消费者 → 授权 AI Agent → Agent 浏览/比较/选择商品 → Agent 发起支付
                                                      ↓
                                              Mastercard Agent Pay
                                                      ↓
                                            代币化凭证 + 身份验证
                                                      ↓
                                              商户接收支付
```

**关键技术组件：**

1. **代币化支付凭证**：
   - 消费者将支付凭证代币化存储
   - Agent 使用代币（而非真实卡号）发起支付
   - 可能使用 MDES 网络代币 + 域限制

2. **身份验证与授权**：
   - 消费者明确授权 Agent 使用其支付凭证
   - 可能集成生物识别认证（如 Mastercard Identity Check）
   - 支出限额和规则控制

3. **商户集成**：
   - 商户需要支持 Agent Pay 标准
   - 可能基于现有 MPGS Direct Payment API
   - 交易标记为 Agent 发起

4. **信任框架**：
   - Agent 注册和认证机制
   - 交易追溯和审计
   - 消费者保护和退款机制

### 12.3 Mastercard AI 战略布局

Mastercard 在 AI 商务领域的更广泛布局：

1. **AI 驱动的欺诈检测**：Decision Intelligence（已部署）
2. **Mastercard Identity Check**：生物识别身份验证
3. **Click to Pay**：标准化在线结账（可为 Agent 提供标准接口）
4. **Smart Subscriptions**：AI 辅助的订阅管理
5. **Open Banking**：通过开放银行数据增强风控

### 12.4 行业影响

Agent Pay 的发布标志着传统卡组织对 AI 代理商务的正式认可，关键意义：

- **建立标准**：可能成为 Agent 支付的行业标准之一
- **合规框架**：在 PCI DSS、PSD2/SCA 等合规框架内规范 Agent 支付
- **信任基础**：利用 Mastercard 的品牌和网络效应建立消费者信任
- **竞争态势**：Visa 等其他卡组织可能跟进类似方案

---

## 13. 核心概念：收单、发卡、授权、清算、退单

### 13.1 交易流程详解

```
[持卡人] → [商户/Agent] → [收单行] → [Mastercard网络] → [发卡行]
                                                          ↓
[持卡人] ← [商户/Agent] ← [收单行] ← [Mastercard网络] ← [授权响应]
```

### 13.2 授权（Authorization）

- 商户向收单行发送授权请求
- Mastercard 网络路由到发卡行
- 发卡行验证卡片、余额、风控规则
- 返回授权码（Approval Code）或拒绝原因
- 资金被冻结（Hold），但尚未转移

### 13.3 清算与结算（Clearing & Settlement）

```
授权 → 扣款(Capture) → 清算(Clearing) → 结算(Settlement)
```

- **Clearing**：交易数据在各方之间交换
- **Settlement**：资金实际从发卡行转移到收单行
- 通常 T+1 到 T+3 个工作日

### 13.4 退单/争议（Chargeback/Dispute）

持卡人可以对交易发起争议：

```
持卡人 → 发卡行（发起争议）→ Mastercard → 收单行 → 商户（回应争议）
```

**时间窗口：** 通常交易后 120 天内
**3DS 的保护**：成功的 3DS 认证将欺诈责任从商户转移到发卡行

### 13.5 对 Agent 支付的影响

- **授权管理**：Agent 需要处理授权成功/失败的各种场景
- **退款处理**：Agent 需要支持退款（REFUND）操作
- **争议处理**：Agent 支付可能面临更多争议，需要有审计追踪

---

## 14. 对 AI Agent 支付协议的适配性分析

### 14.1 Mastercard 作为 Agent 支付通道的优势

| 能力 | 适配度 | 说明 |
|------|--------|------|
| 代币化 | ⭐⭐⭐⭐⭐ | 完善的网关+网络代币化，Agent 无需接触真实卡号 |
| MIT 支持 | ⭐⭐⭐⭐⭐ | Unscheduled MIT 完美适配 Agent 按需支付 |
| 全球覆盖 | ⭐⭐⭐⭐⭐ | 全球网络，支持多币种 |
| API 成熟度 | ⭐⭐⭐⭐⭐ | REST API v100，文档完善 |
| 安全标准 | ⭐⭐⭐⭐ | 3DS、EMV、PCI DSS 完整体系 |
| Agent Pay | ⭐⭐⭐⭐ | 已发布专门方案（2025年） |
| PayFac 支持 | ⭐⭐⭐⭐ | 支持平台/市场模式 |
| 实时推送 | ⭐⭐⭐⭐ | Mastercard Send 支持实时付款 |

### 14.2 挑战与限制

| 挑战 | 严重度 | 缓解措施 |
|------|--------|---------|
| 3DS 要求人工交互 | 高 | 使用 MIT 框架，一次授权，Agent 自动后续支付 |
| PCI DSS 合规 | 中 | 通过 PayFac 隔离，Agent 只使用代币 |
| 微交易成本 | 中 | 卡组织手续费可能使小额交易不经济 |
| 退单风险 | 中 | 建立完善的审计追踪和授权记录 |
| Agent 身份验证 | 中 | 等待 Agent Pay 标准成熟 |
| 实时性要求 | 低 | 授权通常秒级完成 |

### 14.3 推荐的 Agent 支付集成架构

```
┌──────────────────────────────────────────────────┐
│                  AI Agent 支付协议层                │
│        (标准化 Agent-to-Agent 支付接口)             │
└────────────────────┬─────────────────────────────┘
                     │
┌────────────────────▼─────────────────────────────┐
│              Payment Facilitator Layer             │
│  ┌────────────┐  ┌────────────┐  ┌────────────┐  │
│  │ 代币管理    │  │ 风控引擎    │  │ 合规管理    │  │
│  └────────────┘  └────────────┘  └────────────┘  │
└────────────────────┬─────────────────────────────┘
                     │
┌────────────────────▼─────────────────────────────┐
│           Mastercard Gateway (MPGS)                │
│  Direct Payment API + Network Tokenization         │
│  ┌────────┐ ┌────────┐ ┌────────┐ ┌────────┐    │
│  │AUTHORIZE│ │  PAY   │ │ REFUND │ │TOKENIZE│    │
│  └────────┘ └────────┘ └────────┘ └────────┘    │
└────────────────────┬─────────────────────────────┘
                     │
┌────────────────────▼─────────────────────────────┐
│             Mastercard 网络                        │
│  ┌─────────────┐  ┌─────────────┐                │
│  │ MDES 代币化  │  │ MC Send 推送│                │
│  └─────────────┘  └─────────────┘                │
└──────────────────────────────────────────────────┘
```

### 14.4 推荐的 Agent 支付流程

**阶段 1：消费者授权（一次性，有人参与）**
```
1. 消费者在安全环境中输入卡号
2. 执行 3DS 认证（INITIATE_AUTHENTICATION → AUTHENTICATE_PAYER）
3. 执行 VERIFY + TOKENIZE，获得代币
4. 建立 Agreement（agreement.id）
5. 设置 storedOnFile=TO_BE_STORED
6. 将代币和协议 ID 安全存储
```

**阶段 2：Agent 自动支付（无人参与）**
```
1. Agent 决定需要支付
2. 使用代币 + agreement.id 构建 MIT 请求
3. 设置 transaction.source=MERCHANT, storedOnFile=STORED
4. 调用 AUTHORIZE 或 PAY
5. 处理响应（成功/失败/需要更多信息）
6. 如需扣款：CAPTURE
7. 如需退款：REFUND
```

---

## 15. 关键 API 端点与接口规格

### 15.1 MPGS REST API 格式

**Base URL：**
- 测试环境：`https://test-gateway.mastercard.com/api/rest/version/{version}/merchant/{merchant_ID}/`
- 生产环境：由 PSP 提供具体 Gateway 域名

**认证：**
- 方式一：HTTP Basic Auth（merchant_ID / API 密码）
- 方式二：SSL 客户端证书

### 15.2 核心操作端点

**支付操作：**
```
PUT /order/{orderID}/transaction/{transactionID}
{
  "apiOperation": "AUTHORIZE" | "PAY" | "CAPTURE" | "REFUND" | "VOID" | "VERIFY"
}
```

**代币操作：**
```
PUT /token/{tokenID}
  → CREATE OR UPDATE TOKEN

GET /token/{tokenID}  
  → RETRIEVE TOKEN

GET /token?{searchCriteria}
  → SEARCH TOKENS

DELETE /token/{tokenID}
  → DELETE TOKEN
```

**3DS 认证：**
```
PUT /order/{orderID}/transaction/{transactionID}
{
  "apiOperation": "INITIATE_AUTHENTICATION"
}

PUT /order/{orderID}/transaction/{transactionID}
{
  "apiOperation": "AUTHENTICATE_PAYER"
}
```

**会话管理：**
```
POST /session
  → CREATE SESSION

PUT /session/{sessionID}
  → UPDATE SESSION
```

### 15.3 关键请求/响应示例

**PAY 请求（使用代币 + 3DS 结果）：**
```json
{
  "apiOperation": "PAY",
  "authentication": {
    "transactionId": "<3ds_transaction_id>"
  },
  "order": {
    "amount": "100",
    "currency": "USD",
    "reference": "<merchant_order_ref>"
  },
  "sourceOfFunds": {
    "token": "<gateway_token>"
  },
  "agreement": {
    "id": "<agreement_id>"
  },
  "transaction": {
    "source": "MERCHANT"
  }
}
```

**MIT AUTHORIZE 请求：**
```json
{
  "apiOperation": "AUTHORIZE",
  "order": {
    "amount": "50.00",
    "currency": "USD"
  },
  "sourceOfFunds": {
    "token": "<gateway_token>",
    "provided": {
      "card": {
        "storedOnFile": "STORED"
      }
    }
  },
  "agreement": {
    "id": "<agreement_id>"
  },
  "transaction": {
    "source": "MERCHANT"
  }
}
```

---

## 16. 参考资料

### 16.1 官方文档链接

| 资源 | URL |
|------|-----|
| Mastercard 开发者门户 | https://developer.mastercard.com |
| MPGS 集成文档 | https://test-gateway.mastercard.com/api/documentation/integrationGuidelines/index.html |
| MPGS API Reference (REST-JSON) | https://test-gateway.mastercard.com/api/documentation/apiDocumentation/rest-json/version/latest/apiReference.html |
| MDES 文档 | https://developer.mastercard.com/mdes-digital-enablement/documentation/ |
| Mastercard Send 文档 | https://developer.mastercard.com/mastercard-send-person-to-person/documentation/ |
| Mastercard Newsroom | https://newsroom.mastercard.com |

### 16.2 MPGS 集成文档目录

从官方站点获取的完整文档结构：

```
MPGS Integration Guide
├── Getting Started
│   ├── Order and Transaction Concepts
│   ├── Payment Actors and Flow
│   ├── Orders
│   ├── Transactions / Transaction Types
│   ├── Identifiers
│   ├── Choosing an Integration Method
│   └── Accessing the API
├── Integration Types
│   ├── Hosted Checkout (SAQ-A)
│   ├── Hosted Session (SAQ-A)
│   ├── Direct Payment (SAQ-D)  ← Agent推荐
│   ├── Hosted Batch
│   ├── Mobile SDK (Android/iOS)
│   └── Shopping Cart Plugin
├── Other Features
│   ├── Payment Methods (Cards, Wallets, APMs)
│   ├── Security & Fraud Prevention
│   │   ├── 3D Secure Authentication (3DS2)
│   │   ├── Token Authentication Service (TAS)
│   │   └── PSD2 SCA Compliance
│   ├── Tokenization
│   │   ├── Gateway Tokenization
│   │   ├── Network Tokenization (MDES/VTS/AETS)
│   │   └── Token Data Migration
│   ├── Stored Credentials (CoF/MIT/CIT)
│   ├── Marketplace Support
│   ├── Payment Plans
│   ├── Mastercard Cloud Commerce
│   └── Risk Assessment
├── API Implementation
│   ├── Authentication Options
│   ├── Setting up API Credentials
│   ├── Error Handling
│   └── Session Authentication
└── Resources
    ├── Test Cards
    ├── Glossary
    ├── FAQs
    └── Migration Guides
```

### 16.3 测试卡号

| 卡类型 | 卡号 | 3DS 支持 |
|--------|------|----------|
| Mastercard (Credit) | 5123 4500 0000 0008 | Yes |
| Mastercard (Credit) | 2223 0000 0000 0007 | Yes |
| Mastercard (Credit) | 5111 1111 1111 1118 | No |
| Mastercard (Credit) | 2223 0000 0000 0023 | No |

---

## 总结

### Mastercard 对 AI Agent 支付协议的核心价值

1. **成熟的代币化体系**：网关代币 + 网络代币（MDES），让 Agent 无需接触真实卡号
2. **MIT 框架**：一次人工授权，后续 Agent 可自动发起无限次支付
3. **Agent Pay 先行者**：Mastercard 是首个推出专门 Agent 支付方案的卡组织
4. **全球覆盖**：覆盖 210+ 国家和地区
5. **完善的 API**：REST API v100，支持 Direct Payment S2S 集成
6. **PayFac 模式**：支持平台作为 Agent 支付的中间层
7. **安全保障**：3DS + 代币化 + 风控的完整安全体系

### 关键技术路径

```
Mastercard 在 Agent 支付中的最佳集成路径：

消费者一次性授权 → 代币化(MDES) → MIT Agreement 
→ Agent 使用 Direct Payment API + Token + MIT 自动支付
→ PayFac 层管理合规和风控
```

---

*文档版本：v1.0*
*最后更新：2025年5月*
*研究范围：Mastercard MPGS, MDES, Send, Agent Pay, 3DS, Tokenization, CoF/MIT*
