-- Expected information gain (bits) of every provider a policy estimated at a unit's first decision (the
-- first call, or the stop if the session stopped at once), so units can be grouped by the provider with the
-- highest estimated value, which need not be the provider the policy called. NULL for policies without
-- estimates and for units stored before this column existed.
ALTER TABLE experiment_result ADD COLUMN first_decision_eig JSONB;
