-- Roles that exist before migrations run, as in docker/compose.yaml. No password: tests never
-- log in as them.
CREATE ROLE debezium WITH LOGIN REPLICATION;
