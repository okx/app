//! Dump the facilitator's `GET /capabilities` response (raw JSON).
//!
//! Run with the same env as the servers:
//!   RUST_LOG=app_facilitator=debug cargo run --example dump_capabilities
//!
//! Used to discover where the permit2 proxy `spender` address lives so the
//! seller can populate `methodDetails.permit2.spender` in challenges.

use app_examples::facilitator;
use app_facilitator::FacilitatorClient;

#[tokio::main]
async fn main() {
    env_logger::init();
    let f = facilitator();
    match f.capabilities().await {
        Ok(c) => {
            println!("protocol = {}", c.protocol);
            println!(
                "methods  = {}",
                serde_json::to_string_pretty(&c.methods).unwrap()
            );
            println!(
                "intents  = {}",
                serde_json::to_string_pretty(&c.intents).unwrap()
            );
        }
        Err(e) => eprintln!("capabilities error: {e}"),
    }
}
