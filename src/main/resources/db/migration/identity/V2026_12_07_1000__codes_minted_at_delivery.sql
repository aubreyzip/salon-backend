-- ADR-0011 (Phase 5 slice 9): codes are minted when the message is sent, by the delivery worker,
-- not when they are requested. Until then a challenge has no code hash and cannot be used.
ALTER TABLE verification_challenge ALTER COLUMN code_hash DROP NOT NULL;
