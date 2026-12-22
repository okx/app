use thiserror::Error;

/// APP/1 errors (aligned with backend error codes). `retryable()` guides SDK retry decisions.
#[derive(Debug, Error)]
pub enum AppPayError {
    // — Non-retryable (requires a new challenge / rejection) —
    #[error("unsupported_protocol")]
    UnsupportedProtocol,
    #[error("unsupported_intent")]
    UnsupportedIntent,
    #[error("unsupported_type")]
    UnsupportedType,
    #[error("unsupported_chain")]
    UnsupportedChain,
    #[error("invalid_params: {0}")]
    InvalidParams(String),
    #[error("signature_invalid")]
    SignatureInvalid,
    #[error("expired")]
    Expired,
    #[error("nonce_used")]
    NonceUsed,
    #[error("duplicate_challenge")]
    DuplicateChallenge,
    #[error("duplicate_offer")]
    DuplicateOffer,
    #[error("payer_blocked")]
    PayerBlocked,
    #[error("risk_address")]
    RiskAddress,
    #[error("transfer_mismatch")]
    TransferMismatch,
    #[error("offer_not_found")]
    OfferNotFound,
    #[error("offer_not_refundable")]
    OfferNotRefundable,
    #[error("refund_exceeds_settled")]
    RefundExceedsSettled,
    // — Retryable —
    #[error("insufficient_balance")]
    InsufficientBalance,
    #[error("tx_not_confirmed")]
    TxNotConfirmed,
    #[error("internal_error: {0}")]
    InternalError(String),
    #[error("{reason}: {message}")]
    Remote {
        reason: String,
        message: String,
        retryable: bool,
    },
    // — Non-terminal (not a failure; query the terminal offer state before deciding) —
    #[error("timeout")]
    Timeout,
}

impl AppPayError {
    /// Whether the error is retryable: only insufficient funds / pending confirmation / server errors.
    pub fn retryable(&self) -> bool {
        matches!(
            self,
            AppPayError::InsufficientBalance
                | AppPayError::TxNotConfirmed
                | AppPayError::InternalError(_)
                | AppPayError::Remote {
                    retryable: true,
                    ..
                }
        )
    }
}
