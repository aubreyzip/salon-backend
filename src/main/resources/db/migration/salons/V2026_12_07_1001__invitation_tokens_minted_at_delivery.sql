-- ADR-0011 (Phase 5 slice 9): invitation tokens are minted when the email is sent, by the delivery
-- worker. Until then an invitation has no token hash and cannot be accepted. The unique constraint
-- on token_hash allows any number of NULLs.
ALTER TABLE staff_invitation ALTER COLUMN token_hash DROP NOT NULL;
