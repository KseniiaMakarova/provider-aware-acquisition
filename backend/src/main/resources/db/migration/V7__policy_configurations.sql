-- Complete policy configuration of a session (family, version, every parameter, budget), so a stored
-- session never depends on presets or configuration files as they are later. NULL for sessions
-- stored before configurations were kept; they run with the preset named by policy_id.
ALTER TABLE acquisition_session ADD COLUMN policy_config JSONB;
