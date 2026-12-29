-- Roles that exist before migrations run, as in docker/compose.yaml (debezium-role and
-- app-roles). No password: tests never log in as them, they check rights with SET ROLE.
CREATE ROLE debezium WITH LOGIN REPLICATION;
CREATE ROLE rosterforge_event_writer WITH LOGIN;
CREATE ROLE rosterforge_view_updater WITH LOGIN;
CREATE ROLE rosterforge_rebuilder WITH LOGIN;
CREATE ROLE rosterforge_reader WITH LOGIN;
