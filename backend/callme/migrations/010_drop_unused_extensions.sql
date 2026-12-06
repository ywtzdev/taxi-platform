-- The postgis/postgis image installs the US "tiger" geocoder, topology and fuzzy string matching into every
-- database. Nothing in callme-core uses them (no geocoding, topology, levenshtein/soundex): their schemas
-- (tiger, tiger_data, topology), tables and indexes are only dead weight in the database and backups.
DROP EXTENSION IF EXISTS postgis_tiger_geocoder CASCADE;
DROP EXTENSION IF EXISTS postgis_topology CASCADE;
DROP EXTENSION IF EXISTS address_standardizer_data_us CASCADE;
DROP EXTENSION IF EXISTS address_standardizer CASCADE;
DROP EXTENSION IF EXISTS fuzzystrmatch CASCADE;
DROP SCHEMA IF EXISTS tiger_data CASCADE;
DROP SCHEMA IF EXISTS tiger CASCADE;
DROP SCHEMA IF EXISTS topology CASCADE;
