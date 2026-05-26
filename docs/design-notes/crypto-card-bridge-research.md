# 加密货币/Web3 协议与传统卡网络桥接研究报告

> 研究日期: 2026-05-14
> 重点: Mastercard 集成模式、Crypto-to-Card 桥接架构

---

## 目录

1. [行业概览](#1-行业概览)
2. [主要参与者与集成模式](#2-主要参与者与集成模式)
3. [Mastercard Crypto Credential 计划](#3-mastercard-crypto-credential-计划)
4. [Visa 加密货币结算能力](#4-visa-加密货币结算能力)
5. [Circle (USDC) 桥接卡支付](#5-circle-usdc-桥接卡支付)
6. [Stripe 加密货币到法币桥接](#6-stripe-加密货币到法币桥接)
7. [On-ramp/Off-ramp 服务商 (MoonPay/Ramp/Transak)](#7-on-rampoff-ramp-服务商)
8. [虚拟卡发行 API (Marqeta/Lithic)](#8-虚拟卡发行-api)
9. [链上协议添加卡支付轨道的技术路径](#9-链上协议添加卡支付轨道的技术路径)
10. [Facilitator 角色分析](#10-facilitator-角色分析)
11. [监管考量 (PCI DSS, KYC/AML)](#11-监管考量)
12. [Agent 场景下的程序化卡支付](#12-agent-场景下的程序化卡支付)
13. [技术架构总结与建议](#13-技术架构总结与建议)

---

## 1. 行业概览

加密货币/Web3 协议与传统卡网络(Visa/Mastercard)的桥接已成为 2024-2026 年最活跃的金融基础设施创新领域之一。核心趋势包括:

- **稳定币成为桥接核心**: USDC、USDT 等稳定币成为 crypto-to-fiat 的首选中间资产
- **虚拟卡即时发行**: 通过 API 即时生成虚拟卡号，实现链上资产到卡网络的秒级转换
- **Agentic Commerce (代理商务)**: AI Agent 自主进行卡支付的新范式正在兴起
- **卡网络主动拥抱**: Mastercard/Visa 均推出专门的加密货币集成计划

### 关键桥接模式分类

```
┌────────────────────────────────────────────────────────────┐
│                    桥接模式总览                               │
├──────────────┬──────────────┬──────────────┬──────────────┤
│  Crypto Card │  On/Off-Ramp │  直接结算     │  虚拟卡发行   │
│  (加密卡)    │  (出入金通道) │  (链上结算)   │  (API 发卡)   │
├──────────────┼──────────────┼──────────────┼──────────────┤
│  Crypto.com  │  MoonPay     │  Visa B2B    │  Marqeta     │
│  Binance     │  Ramp        │  Connect     │  Lithic      │
│  Coinbase    │  Transak     │  MC Multi-   │  Stripe      │
│  BitPay      │  Stripe      │  Token Net   │  Issuing     │
│              │  Onramp      │              │              │
└──────────────┴──────────────┴──────────────┴──────────────┘
```

---

## 2. 主要参与者与集成模式

### 2.1 Mastercard 加密合作伙伴生态

Mastercard 已与超过 100 家加密公司建立合作关系，涵盖以下类别:

| 类别 | 合作伙伴 | 集成模式 |
|------|---------|---------|
| 交易所卡 | Binance, Crypto.com, Gemini, BitPay | 预付/借记卡绑定加密钱包 |
| 稳定币合作 | Circle (USDC), Paxos | 直接结算和跨境支付 |
| 钱包服务 | MetaMask (Consensys), Ledger | 卡购买/出售加密资产 |
| On/Off-Ramp | MoonPay, Transak, Sardine | 法币出入金 |
| 卡发行平台 | Marqeta, i2c, Galileo | 底层发卡基础设施 |
| DeFi 桥接 | Baanx, Nexo | DeFi 协议到卡网络 |

### 2.2 Mastercard 关键技术产品

1. **Mastercard Crypto Credential** - 链上身份验证标准
2. **Mastercard Multi-Token Network (MTN)** - 多代币网络，支持链上资产清算
3. **Mastercard Send** - 实时推送支付（crypto off-ramp 可用）
4. **Mastercard Track Business Payment Service** - B2B 跨境支付
5. **Mastercard Digital Enablement Service (MDES)** - 代币化服务

---

## 3. Mastercard Crypto Credential 计划

### 3.1 概述

Mastercard Crypto Credential 是一个跨链验证标准，为加密货币交易提供可信身份层。

### 3.2 核心功能

```
┌─────────────────────────────────────────────────────┐
│            Mastercard Crypto Credential              │
├─────────────────────────────────────────────────────┤
│                                                      │
│  1. 身份验证 (Identity Verification)                  │
│     - 与 KYC 提供商集成                               │
│     - 跨平台身份互认                                  │
│     - 符合 Travel Rule 要求                           │
│                                                      │
│  2. 地址别名 (Address Aliasing)                       │
│     - 将复杂链上地址映射为人类可读别名                   │
│     - 类似 email 地址风格: user@exchange.com           │
│     - 跨交易所/钱包互操作                              │
│                                                      │
│  3. 合规检查 (Compliance Checks)                      │
│     - 发送前验证接收方是否支持该资产和链                  │
│     - 自动检查制裁名单                                 │
│     - 交易限额验证                                    │
│                                                      │
│  4. 链上活动与传统支付桥接                              │
│     - 用 Credential 关联链上地址与传统支付身份           │
│     - 支持 crypto-to-card 流程中的身份验证              │
│                                                      │
└─────────────────────────────────────────────────────┘
```

### 3.3 合作伙伴

首批参与交易所包括: Bit2Me, Lirium, Mercado Bitcoin, Foxbit 等（拉美市场为首发）。后续扩展至全球。

### 3.4 技术集成模式

- **API 接入**: 交易所/钱包通过 Mastercard API 进行 Credential 验证
- **标准**: 基于 W3C Verifiable Credentials 和 DID（去中心化身份）标准
- **链支持**: 以太坊、Polygon、Solana、Avalanche 等多链
- **与卡支付的关联**: Credential 验证通过后，可解锁 Mastercard 支付轨道用于 crypto off-ramp

---

## 4. Visa 加密货币结算能力

### 4.1 Visa 的加密策略

| 功能 | 详情 |
|------|------|
| USDC 结算 | 2021年起支持 Crypto.com 用 USDC 在以太坊上结算 Visa 交易 |
| 链上结算扩展 | 扩展至 Solana, Polygon 等高吞吐链 |
| Visa B2B Connect | 基于分布式账本的 B2B 跨境支付 |
| Visa+ | 跨钱包/支付应用互操作 |
| CBDC 研究 | 与多家央行合作 CBDC 试点 |

### 4.2 Visa vs Mastercard 对比

| 维度 | Visa | Mastercard |
|------|------|-----------|
| 稳定币结算 | USDC on Ethereum/Solana | Multi-Token Network |
| 身份标准 | 尚未公开专门标准 | Crypto Credential |
| 合作伙伴 | Crypto.com, Coinbase, Circle | Binance, Circle, MoonPay |
| 开放程度 | 相对保守，需深度商务合作 | 开发者友好，API 文档更开放 |
| 发卡平台 | Visa Direct, Marqeta | MDES, Marqeta, Lithic |

---

## 5. Circle (USDC) 桥接卡支付

### 5.1 Circle 开发者平台能力

基于实际网站数据 (circle.com/developer)，Circle 提供以下产品:

```
Circle 产品矩阵:
├── Arc - 稳定币原生金融应用基础设施
├── Circle Wallets - 嵌入式安全钱包
├── Circle Contracts - 智能合约部署管理
├── CCTP (Cross-Chain Transfer Protocol) - 跨链 USDC 转账
├── Circle Paymaster - 用 USDC 支付 Gas 费
└── Circle Gateway - 跨链统一 USDC 余额
```

### 5.2 USDC 到卡支付的桥接路径

```
用户 USDC 余额
    │
    ▼
Circle Wallets (托管/MPC 钱包)
    │
    ▼
Circle Arc (法币出入金基础设施)
    │
    ├── 路径 A: Circle → Partner Bank → ACH/Wire → 用户银行账户
    │
    ├── 路径 B: Circle → Marqeta/Lithic → 虚拟卡发行 → Mastercard/Visa 网络
    │
    └── 路径 C: Circle → Stripe Connect → 商户收款
```

### 5.3 CCTP (跨链转账协议) 的桥接意义

CCTP 允许 USDC 在不同区块链之间原生转移，这对于多链 DeFi 协议桥接到单一 off-ramp 通道至关重要:

- **资本效率**: 1:1 native burn-and-mint，无需流动性池
- **支持链**: Ethereum, Avalanche, Arbitrum, Optimism, Base, Polygon, Solana, Noble (Cosmos) 等
- **与卡支付的关系**: 不论用户在哪条链上持有 USDC，都可以通过 CCTP 汇聚到 off-ramp 链，再通过虚拟卡发行支付

---

## 6. Stripe 加密货币到法币桥接

### 6.1 Stripe Crypto 产品线

基于 Stripe Docs (docs.stripe.com/crypto) 的实际数据，Stripe 提供:

```
Stripe Crypto 产品:
├── 稳定币支付接受 (Accept Stablecoins)
│   └── 商户直接接受 USDC/USDT 支付
│
├── Fiat-to-Crypto Onramp
│   ├── Embedded Onramp (嵌入式组件)
│   ├── Embedded Components Onramp
│   └── KYC 集成指南
│
├── Crypto Payouts
│   └── 通过 Connect 向用户支付加密货币
│
└── Agentic Commerce (代理商务) ← 新增重要功能
    ├── For Sellers - 通过 AI Agent 销售
    ├── For Agents - 在 AI 界面嵌入商务
    ├── Machine Payments (MPP - Machine Payment Protocol)
    ├── x402 协议 (HTTP 402 支付)
    ├── Shared Payment Tokens
    ├── Universal Commerce Protocol
    └── Agentic Commerce Protocol (ACP)
```

### 6.2 Stripe Onramp 集成模式

```javascript
// Stripe Onramp 嵌入示例 (概念性)
// 允许用户用信用卡/借记卡购买加密货币
const onrampSession = await stripe.crypto.onramp.sessions.create({
  wallet_address: '0x...',
  destination_currency: 'usdc',
  destination_network: 'ethereum',
  source_currency: 'usd',
  source_amount: 100
});
```

### 6.3 Stripe Agentic Commerce — 最新核心能力

**这是 2025-2026 年最重要的突破性进展:**

- **MPP (Machine Payment Protocol)**: AI Agent 可以使用预授权的支付方式自主完成交易
- **x402 协议**: 基于 HTTP 402 状态码的机器间微支付协议
- **Shared Payment Tokens**: 可以在多个 Agent 间共享的支付凭证
- **ACP (Agentic Commerce Protocol)**: 标准化的 Agent 商务交互协议

这意味着: **一个链上协议不仅可以通过 Stripe 桥接到传统卡网络，还可以让 AI Agent 代表用户自动完成卡支付。**

### 6.4 Stripe Issuing (虚拟卡发行)

Stripe 同时提供虚拟卡发行能力:
- API 程序化创建虚拟卡
- 支持 Visa 网络
- 可设置消费控制（MCC 限制、单笔限额等）
- 与 Stripe Connect 集成，支持平台模式
- 适合 Agent 场景：为每个 AI Agent 分配专属虚拟卡

---

## 7. On-ramp/Off-ramp 服务商

### 7.1 MoonPay

| 功能 | 详情 |
|------|------|
| 支持方向 | Buy (On-ramp) + Sell (Off-ramp) |
| 支付方式 | 信用卡/借记卡(Visa/MC), Apple Pay, Google Pay, 银行转账 |
| 集成方式 | Widget SDK, API, React Native SDK |
| KYC | 内置 KYC，分层验证 |
| 覆盖 | 160+ 国家, 80+ 加密资产 |
| 与协议集成 | 多个 DeFi 协议使用 MoonPay 作为出入金通道 |

### 7.2 Ramp

| 功能 | 详情 |
|------|------|
| 特色 | 专注欧洲市场，开放银行集成 |
| Off-ramp | 支持加密 → 银行账户/卡 |
| 集成 | SDK Widget, API |
| 监管 | 多国持牌 (英国 FCA, 波兰 KNF 等) |

### 7.3 Transak

| 功能 | 详情 |
|------|------|
| 特色 | 全球覆盖最广的 on-ramp 之一 |
| 支付 | Visa/MC, 当地支付方式 |
| 集成 | Widget, API, React SDK |
| 链支持 | 75+ 区块链 |

### 7.4 Off-ramp 技术流程

```
链上代币 (ERC-20)
    │
    ▼
Off-ramp 服务商 (MoonPay/Ramp/Transak)
    │
    ├── 1. 验证用户身份 (KYC)
    ├── 2. 接收链上代币（用户 approve → 转入服务商合约/地址）
    ├── 3. 执行 crypto → fiat 兑换（通过 OTC 或交易所）
    ├── 4. 通过以下方式出金:
    │       ├── A. 银行转账 (ACH/SEPA/Wire)
    │       ├── B. Visa Direct / Mastercard Send (推送到借记卡)
    │       └── C. 虚拟卡余额充值
    └── 5. 完成
```

---

## 8. 虚拟卡发行 API

### 8.1 Marqeta

**基于实际网站数据 (marqeta.com/platform/virtual-cards):**

核心能力:
- **即时虚拟卡发行**: API 创建虚拟 Visa/Mastercard 卡号
- **JIT (Just-In-Time) Funding**: 授权时实时注资（核心！适合 crypto 场景）
- **Dynamic Spend Controls**: 实时消费控制
- **PCI Compliant Widgets**: PCI 合规的卡号展示组件
- **Open API & Webhooks**: 完整的 RESTful API
- **Digital Wallets & Tokenization**: 支持 Apple Pay/Google Pay

```
Marqeta JIT Funding 与 Crypto 桥接:

用户发起 Mastercard 支付
    │
    ▼
Marqeta 收到授权请求 → 发送 JIT Funding Webhook
    │
    ▼
协议后端收到 Webhook
    │
    ├── 1. 检查用户链上余额
    ├── 2. 锁定/扣减链上代币
    ├── 3. 调用 OTC/流动性提供商兑换为法币
    ├── 4. 返回 JIT Funding 响应 (approve + amount)
    │
    ▼
Marqeta 完成授权 → 商户收到支付确认
```

**Marqeta 关键 API:**
- `POST /cards` - 创建虚拟卡
- `POST /cards/{token}/showtokens` - 获取卡号（PCI 安全环境）
- `POST /simulate/authorization` - 模拟授权
- JIT Funding Gateway - Webhook 驱动的实时注资

### 8.2 Lithic

**基于实际网站数据 (lithic.com):**

Lithic 自我定位为 "Enterprise issuer processing infrastructure"，提供:

核心产品:
- **Card Issuing**: 为个人和企业发行虚拟/实体卡
- **Accounts & Payment Hub**: 灵活的账本和账户
- **Program Management**: 银行、网络、监管合规外包
- **Transaction Processing**: 99.99%+ uptime
- **Fraud & Risk Controls**: 主动保护规则

**特别值得注意 — Lithic 的 Stablecoin 解决方案:**

Lithic 网站明确列出 "Stablecoin" 作为独立解决方案 (`/solutions/stablecoin`)，描述为 "Digital currencies with reach"。这意味着 Lithic 已经有专门的 crypto-to-card 桥接方案。

**Lithic 的 Agentic Commerce 解决方案:**

Lithic 同样列出 "Agentic Commerce" (`/solutions/agentic-commerce`)，描述为 "Realtime payments with AI"。这表明 Lithic 正在为 AI Agent 提供专门的卡发行和支付能力。

**网络连接**: 直连 Mastercard, Visa, American Express  
**合规**: SOC 1 Type 1, SOC 2 Type 2, PCI DSS, ISO 27001

**Lithic 关键 API:**
- 创建卡: `POST /v1/cards`
- 资金来源: 支持多种 funding source
- 授权控制: 实时 webhook
- 文档: docs.lithic.com

### 8.3 其他虚拟卡发行商

| 平台 | 特色 | 卡网络 | 适合场景 |
|------|------|--------|---------|
| **Stripe Issuing** | 与 Stripe 生态深度集成 | Visa | 平台/SaaS |
| **Marqeta** | JIT Funding, 最灵活 | Visa, Mastercard | Crypto 卡, Agent |
| **Lithic** | 开发者友好, Stablecoin 原生支持 | Visa, MC, Amex | Crypto, Agent |
| **i2c** | 全球覆盖, 多币种 | Visa, Mastercard | 大型企业 |
| **Galileo (SoFi)** | Banking-as-a-Service | Visa, Mastercard | 数字银行 |
| **Highnote** | 新一代发卡平台 | Visa | 灵活的卡产品 |

---

## 9. 链上协议添加卡支付轨道的技术路径

### 9.1 当前架构 (ERC-20/Permit2 结算)

```
发送方 Wallet
    │
    ├── approve(spender, amount)  或
    ├── permit2.permit(...)
    │
    ▼
Protocol Smart Contract
    │
    ├── transferFrom(sender, recipient, amount)
    │
    ▼
接收方 Wallet
```

### 9.2 添加卡支付轨道的架构方案

#### 方案 A: 虚拟卡发行模式 (推荐)

```
┌─────────────────────────────────────────────────────────┐
│                  Protocol Backend                        │
│                                                          │
│  ┌──────────┐    ┌──────────────┐    ┌──────────────┐  │
│  │ On-chain  │    │ Payment      │    │ Card Issuing │  │
│  │ Settlement│    │ Router       │    │ Module       │  │
│  │ Module    │    │ (决策层)      │    │              │  │
│  └────┬─────┘    └──────┬───────┘    └──────┬───────┘  │
│       │                 │                    │           │
│       │    ┌────────────┤                    │           │
│       │    │            │                    │           │
│       ▼    ▼            ▼                    ▼           │
│  ┌─────────┐    ┌──────────────┐    ┌──────────────┐  │
│  │ERC-20/  │    │Crypto→Fiat   │    │Marqeta/Lithic│  │
│  │Permit2  │    │Exchange      │    │Virtual Card  │  │
│  │Contract │    │(Circle/OTC)  │    │API           │  │
│  └────┬────┘    └──────┬───────┘    └──────┬───────┘  │
│       │                │                    │           │
└───────┼────────────────┼────────────────────┼───────────┘
        │                │                    │
        ▼                ▼                    ▼
   区块链网络        流动性提供商      Mastercard/Visa 网络
```

**流程:**
1. 用户选择支付方式（链上 or 卡支付）
2. 如选择卡支付:
   a. 协议后端通过 Marqeta/Lithic API 创建虚拟卡
   b. 用户链上代币通过 off-ramp 兑换为法币
   c. 法币注资到虚拟卡 (JIT Funding 或预注资)
   d. 使用虚拟卡在 Mastercard/Visa 网络完成支付

#### 方案 B: Stripe 集成模式

```
Protocol Smart Contract
    │
    ▼
Protocol Backend (API Server)
    │
    ├── 链上路径: 直接调用合约
    │
    └── 卡支付路径:
        │
        ├── Stripe Payment Intent (接受卡支付)
        │   └── 用户输入卡信息 → Stripe 处理 → 返回确认
        │
        └── Stripe Checkout / Payment Links
            └── 无需前端集成的支付页面
```

#### 方案 C: Hybrid (混合模式 — 最佳实践)

```
用户触发支付
    │
    ▼
Payment Router (支付路由)
    │
    ├── 条件1: 用户有链上余额且 gas 费合理
    │   └── ERC-20 / Permit2 链上结算
    │
    ├── 条件2: 用户选择卡支付
    │   ├── 已有卡信息 → Stripe/Checkout
    │   └── 通过虚拟卡 → Marqeta/Lithic
    │
    ├── 条件3: AI Agent 自主支付
    │   ├── Stripe Agentic Commerce (MPP/x402)
    │   └── Lithic Agentic Commerce 虚拟卡
    │
    └── 条件4: 跨境支付
        ├── Circle CCTP (跨链 USDC)
        └── Mastercard Send (推送到卡)
```

---

## 10. Facilitator 角色分析

### 10.1 什么是 Facilitator？

在 crypto-to-card 桥接架构中，**Facilitator（促成方）** 是连接链上协议与传统卡网络的中间服务层。

### 10.2 Facilitator 的核心职责

```
┌─────────────────────────────────────────────────────┐
│                 Facilitator 角色                      │
├─────────────────────────────────────────────────────┤
│                                                      │
│  1. 身份验证与合规                                     │
│     - 执行 KYC/AML 检查                               │
│     - 维护用户身份与链上地址的映射                       │
│     - 满足 Travel Rule 要求                            │
│                                                      │
│  2. 资产转换 (Crypto → Fiat)                          │
│     - 管理 OTC 流动性                                  │
│     - 执行市场兑换                                     │
│     - 管理汇率风险                                     │
│                                                      │
│  3. 卡网络接入                                        │
│     - 持有 Mastercard/Visa 发卡许可(或通过 BIN Sponsor) │
│     - 管理 BIN 范围                                    │
│     - 处理授权/清算/结算                               │
│                                                      │
│  4. 资金管理                                          │
│     - 管理 FBO (For Benefit Of) 账户                   │
│     - JIT Funding 逻辑                                │
│     - 结算对账                                        │
│                                                      │
│  5. 风险管理                                          │
│     - 欺诈检测                                        │
│     - 交易限额管理                                     │
│     - 争议/退款处理                                    │
│                                                      │
│  6. PCI DSS 合规                                      │
│     - 安全存储卡数据                                   │
│     - 加密传输                                        │
│     - 访问控制                                        │
│                                                      │
└─────────────────────────────────────────────────────┘
```

### 10.3 谁可以充当 Facilitator？

| 类型 | 示例 | 优势 | 挑战 |
|------|------|------|------|
| 发卡处理商 | Marqeta, Lithic | 技术成熟, API 完善 | 需要 BIN Sponsor |
| 支付服务商 | Stripe, Adyen | 全栈能力 | 加密原生支持有限 |
| Crypto 公司 | Circle, BitPay | 理解加密生态 | 卡网络关系建设中 |
| BaaS 平台 | Unit, Treasury Prime | 银行关系好 | 加密合规经验少 |
| 自建 | 协议自己做 | 完全控制 | 监管成本极高 |

### 10.4 Facilitator 许可要求

- **MTL (Money Transmitter License)**: 美国各州
- **EMI (Electronic Money Institution)**: 欧盟/英国
- **BIN Sponsorship**: 通过合作银行获得卡 BIN
- **PCI DSS Level 1**: 处理卡数据的最高标准
- **SOC 2 Type II**: 安全审计

---

## 11. 监管考量

### 11.1 PCI DSS (Payment Card Industry Data Security Standard)

```
PCI DSS 4.0 关键要求 (适用于 crypto-to-card 场景):

要求 1: 安装和维护网络安全控制
要求 2: 安全配置所有系统组件
要求 3: 保护存储的账户数据
    → 加密存储卡号 (PAN)
    → 不存储 CVV2/CVC2
    → 令牌化替代明文存储
要求 4: 使用强加密保护传输中的持卡人数据
    → TLS 1.2+
要求 5: 防范恶意软件
要求 6: 开发和维护安全系统
    → 安全编码实践
    → 漏洞管理
要求 7: 限制业务需要的访问
要求 8: 识别用户并认证访问
    → MFA (多因素认证)
要求 9: 限制物理访问
要求 10: 日志和监控
要求 11: 定期测试安全系统
要求 12: 信息安全策略
```

**对 Crypto 协议的影响:**
- 如果使用 Marqeta/Lithic 等平台，**不需要自己达到 PCI DSS 合规**（由平台承担）
- 如果使用 PCI 合规 Widget（Marqeta PCI Widgets, Stripe Elements），可最小化合规范围
- 建议使用 **tokenization** 避免直接处理卡数据

### 11.2 KYC/AML (了解你的客户 / 反洗钱)

```
KYC 分层方案 (适用于 crypto-to-card):

Level 0 (零 KYC): 
    → 仅允许极小额交易 (如 <$100)
    → 仅限预付卡
    → 某些司法管辖区不允许

Level 1 (基础 KYC):
    → 姓名 + 邮箱 + 手机验证
    → 允许中等额度 (~$1,000/月)
    → 使用 MoonPay/Transak 的内置 KYC

Level 2 (增强 KYC):
    → 身份证件验证 (护照/驾照)
    → 地址验证
    → 允许较高额度 (~$10,000/月)
    → 使用 Stripe Identity / Onfido / Jumio

Level 3 (全面 KYC/EDD):
    → 资金来源证明
    → 增强尽职调查
    → 无限额 (根据风评)
    → 企业客户额外需要 KYB
```

### 11.3 Travel Rule

- **FATF Travel Rule**: 超过 $1,000 的加密转账需要传递发送方和接收方身份信息
- **Mastercard Crypto Credential** 旨在解决这一问题
- 在 crypto-to-card 场景中，off-ramp 服务商需要收集并传递这些信息

### 11.4 各地区监管差异

| 地区 | 关键法规 | 卡集成影响 |
|------|---------|-----------|
| 美国 | FinCEN BSA, 各州 MTL | 需要 MTL + 与持牌银行合作 |
| 欧盟 | MiCA, PSD2, DORA | MiCA 统一框架利好，PSD2 SCA 增加摩擦 |
| 英国 | FCA 注册, Travel Rule | 需要 FCA crypto 注册 |
| 新加坡 | PSA (Payment Services Act) | 需要 MAS 许可 |
| 香港 | VASP 许可制度 | 需要 SFC 许可 |
| 日本 | JFSA 注册 | 严格但清晰的框架 |

---

## 12. Agent 场景下的程序化卡支付

### 12.1 无需人工输入卡号的程序化支付

**这是本研究最具前瞻性的部分。**以下 API 支持不需要人类手动输入卡号的程序化支付:

#### A. Stripe Agentic Commerce

```
关键产品:
├── MPP (Machine Payment Protocol)
│   → AI Agent 使用预授权的 PaymentMethod 自主支付
│   → 无需用户每次输入卡号
│
├── x402 (HTTP 402 Protocol)
│   → 机器间微支付
│   → Agent 请求资源 → 收到 402 → 自动支付 → 获取资源
│
├── Shared Payment Tokens
│   → 用户预授权一个支付令牌
│   → 多个 Agent 可共享使用
│   → 设置限额和范围控制
│
└── Agentic Commerce Protocol (ACP)
    → 标准化 Agent 商务协议
    → 与 Stripe MCP (Model Context Protocol) 集成
```

#### B. Marqeta 虚拟卡 + JIT Funding

```
AI Agent 支付流程:
1. 为 Agent 预创建虚拟 Mastercard/Visa 卡
2. Agent 使用虚拟卡号进行在线支付
3. 每次授权时，JIT Funding webhook 触发:
   a. 验证 Agent 权限
   b. 检查预算限额
   c. 从链上余额/法币池注资
4. 完成支付
```

#### C. Lithic Agentic Commerce

```
Lithic 专门的 Agent 方案:
1. 通过 API 为每个 Agent 创建专用虚拟卡
2. 设置粒度化的消费规则:
   - MCC (商户类别) 限制
   - 单笔/日/月限额
   - 地理限制
   - 时间窗口
3. 实时 webhook 监控
4. 即时冻结/解冻能力
```

#### D. Mastercard 开放 API

Mastercard Developer Portal (developer.mastercard.com) 提供的相关 API:

| API | 用途 |
|-----|------|
| Mastercard Send | 推送支付到借记卡/预付卡 |
| MDES (Digital Enablement) | 代币化，虚拟卡管理 |
| Mastercard Payment Gateway | 支付网关集成 |
| In Control | 虚拟卡管理和控制 |
| Track | B2B 支付跟踪 |

### 12.2 Agent 支付安全架构

```
┌─────────────────────────────────────────────────────┐
│              Agent Payment Security                  │
├─────────────────────────────────────────────────────┤
│                                                      │
│  1. 预授权机制                                        │
│     - 用户提前设定 Agent 支付权限                      │
│     - 类似 ERC-20 approve() 的链下版本                │
│     - 可随时撤销                                     │
│                                                      │
│  2. 限额控制                                         │
│     - 单笔上限                                       │
│     - 日/周/月累计上限                                │
│     - MCC 白名单/黑名单                               │
│     - 商户白名单                                     │
│                                                      │
│  3. 实时监控                                         │
│     - 每笔交易 webhook 通知                           │
│     - 异常检测自动冻结                                │
│     - 人类审批(可配置阈值)                             │
│                                                      │
│  4. 审计追踪                                         │
│     - 完整交易日志                                    │
│     - Agent 身份追踪                                  │
│     - 关联链上交易 hash                               │
│                                                      │
└─────────────────────────────────────────────────────┘
```

---

## 13. 技术架构总结与建议

### 13.1 推荐架构 (针对现有链上协议添加卡支付)

```
┌──────────────────────────────────────────────────────────┐
│                    Protocol Layer                         │
│  ┌────────────┐  ┌────────────┐  ┌───────────────────┐  │
│  │ Smart      │  │ Backend    │  │ Payment Router    │  │
│  │ Contracts  │  │ Services   │  │ (统一支付入口)     │  │
│  │ (ERC-20/   │  │            │  │                   │  │
│  │  Permit2)  │  │            │  │  ├ On-chain       │  │
│  └─────┬──────┘  └─────┬──────┘  │  ├ Card (Stripe)  │  │
│        │               │         │  ├ VCard (Lithic)  │  │
│        │               │         │  └ Agent (MPP)     │  │
│        │               │         └───────┬───────────┘  │
│        │               │                 │               │
└────────┼───────────────┼─────────────────┼───────────────┘
         │               │                 │
         ▼               ▼                 ▼
    ┌─────────┐   ┌───────────┐   ┌──────────────────┐
    │Blockchain│   │Circle/OTC │   │Stripe / Lithic / │
    │Network   │   │Liquidity  │   │Marqeta           │
    └─────────┘   └───────────┘   └────────┬─────────┘
                                           │
                                           ▼
                                   ┌──────────────┐
                                   │ Mastercard / │
                                   │ Visa Network │
                                   └──────────────┘
```

### 13.2 实施建议

| 阶段 | 行动 | 推荐服务商 | 工期估计 |
|------|------|-----------|---------|
| Phase 1 | 集成 Stripe Checkout 接受卡支付 | Stripe | 2-4 周 |
| Phase 2 | 添加 On/Off-Ramp | MoonPay or Transak | 4-6 周 |
| Phase 3 | 虚拟卡发行 (用户场景) | Lithic (有 Stablecoin 方案) | 6-8 周 |
| Phase 4 | Agent 程序化支付 | Stripe MPP + Lithic | 8-12 周 |
| Phase 5 | Mastercard 深度集成 | Mastercard Crypto Credential | 12+ 周 |

### 13.3 技术选型对比

| 需求 | 最佳选择 | 理由 |
|------|---------|------|
| 最快接受卡支付 | Stripe Payment Links | 零代码，即刻上线 |
| 虚拟卡发行 (Crypto-native) | Lithic | 原生 Stablecoin 支持 + Agent 方案 |
| JIT Funding (链上余额即时扣款) | Marqeta | JIT Funding 最成熟 |
| Agent 自主支付 | Stripe MPP + Lithic | 两者互补 |
| 跨境 Crypto Off-ramp | Circle CCTP + Mastercard Send | 最佳组合 |
| 合规最简路径 | 使用 Stripe/Lithic 全托管 | 平台承担 PCI/KYC |
| Mastercard 专属集成 | Marqeta (MC BIN) + MC Crypto Credential | Mastercard 生态 |

### 13.4 关键 API 端点汇总

```
=== Stripe ===
POST /v1/payment_intents          → 创建支付意图
POST /v1/issuing/cards            → 创建虚拟卡
POST /v1/crypto/onramp/sessions   → 创建 On-ramp 会话

=== Lithic ===
POST /v1/cards                    → 创建虚拟卡
POST /v1/accounts                 → 创建账户
PATCH /v1/cards/{card_token}      → 更新卡设置

=== Marqeta ===
POST /v1/cards                    → 创建虚拟卡
POST /v1/gpaorders                → GPA 账户注资
POST /v1/jit_funding              → JIT Funding 配置

=== Circle ===
POST /v1/wallets                  → 创建钱包
POST /v2/payouts                  → 法币出金
POST /v1/transfers                → USDC 转账

=== Mastercard ===
POST /send/v1/partners/{id}/transfers  → Mastercard Send
POST /mdes/digitization/...            → 代币化
```

---

## 附录 A: 术语表

| 术语 | 含义 |
|------|------|
| BIN | Bank Identification Number - 卡号前 6-8 位 |
| BIN Sponsor | 提供 BIN 的合作银行 |
| JIT Funding | Just-In-Time Funding - 授权时实时注资 |
| MDES | Mastercard Digital Enablement Service |
| MCC | Merchant Category Code - 商户类别代码 |
| PCI DSS | 支付卡行业数据安全标准 |
| MTL | Money Transmitter License - 货币转移许可 |
| EMI | Electronic Money Institution - 电子货币机构 |
| FBO | For Benefit Of - 受益人账户 |
| CCTP | Cross-Chain Transfer Protocol (Circle) |
| MTN | Multi-Token Network (Mastercard) |
| SCA | Strong Customer Authentication (PSD2) |
| ACP | Agentic Commerce Protocol (Stripe) |
| MPP | Machine Payment Protocol (Stripe) |

## 附录 B: 参考资源

- Mastercard Developer Portal: developer.mastercard.com
- Circle Developer Hub: circle.com/developer
- Stripe Crypto Docs: docs.stripe.com/crypto
- Stripe Agentic Commerce: docs.stripe.com/agentic-commerce
- Marqeta Platform: marqeta.com/platform
- Lithic Docs: docs.lithic.com
- MoonPay Integration: docs.moonpay.com
- Ramp Network: docs.ramp.network
- Transak: docs.transak.com

---

*本报告基于公开可用的产品文档、API 文档和新闻稿编写。具体 API 端点和功能可能随产品更新而变化。建议在实施前查阅最新官方文档。*
