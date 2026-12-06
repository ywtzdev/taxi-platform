CREATE TABLE customer_dispatch_settings(singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),offer_seconds integer NOT NULL DEFAULT 10 CHECK(offer_seconds BETWEEN 1 AND 60),revision bigint NOT NULL DEFAULT 0);
INSERT INTO customer_dispatch_settings(singleton) VALUES(true);
DO $$ DECLARE field text;typ text;target text; BEGIN
 FOR target,field,typ IN SELECT * FROM (VALUES ('RideOrder','customerOfferTimeoutSeconds','integer'),('RideOrder','customerDemandFare','bigint'),('DispatchOffer','expiresAt','bigint')) v LOOP
 EXECUTE format('ALTER TABLE app.%I ADD COLUMN IF NOT EXISTS %I %s',target,field,typ);
 UPDATE app._schema SET schema=jsonb_set(schema,'{attributes}',coalesce(schema->'attributes','[]'::jsonb)||jsonb_build_array(jsonb_build_object('key',field,'type','integer','status','available','required',false,'array',false,'min',0,'max',CASE WHEN field='expiresAt' THEN 9007199254740991 WHEN field='customerOfferTimeoutSeconds' THEN 60 ELSE 100000000 END,'default',null))) WHERE collection=target AND NOT EXISTS(SELECT 1 FROM jsonb_array_elements(coalesce(schema->'attributes','[]'::jsonb)) a WHERE a->>'key'=field);
 END LOOP;
 IF EXISTS(SELECT 1 FROM pg_roles WHERE rolname='mingalarpar_app') THEN GRANT SELECT,UPDATE ON customer_dispatch_settings TO mingalarpar_app;END IF;
END $$;
