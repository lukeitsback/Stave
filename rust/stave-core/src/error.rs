use thiserror::Error;

#[derive(Debug, Clone, PartialEq, Eq, Error)]
pub enum StaveError {
    #[error("network error: {0}")]
    Network(String),
    #[error("bot challenge: {0}")]
    BotChallenge(String),
    #[error("auth expired: {0}")]
    AuthExpired(String),
    #[error("not found: {0}")]
    NotFound(String),
    #[error("io error: {0}")]
    Io(String),
    #[error("database error: {0}")]
    Database(String),
    #[error("invalid input: {0}")]
    InvalidInput(String),
}

pub type StaveResult<T> = Result<T, StaveError>;
