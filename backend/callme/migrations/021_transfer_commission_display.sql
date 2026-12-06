-- TRANSFER_COMMISSION_DISPLAY_V1: the accepting company shows the origin's commission kind/amount
-- on a transferred order (order popup + private chat information).
DO $$
BEGIN
 IF to_regclass('app."RideOrder"') IS NOT NULL THEN
  ALTER TABLE app."RideOrder" ADD COLUMN IF NOT EXISTS "transferCommissionKind" varchar(16);
  ALTER TABLE app."RideOrder" ADD COLUMN IF NOT EXISTS "transferCommissionKs" bigint;
  UPDATE app._schema SET schema=jsonb_set(schema,'{attributes}',coalesce(schema->'attributes','[]'::jsonb)||
   jsonb_build_array(jsonb_build_object('key','transferCommissionKind','type','string','status','available','required',false,'array',false,'size',16,'default',null)))
   WHERE collection='RideOrder' AND NOT EXISTS(SELECT 1 FROM jsonb_array_elements(coalesce(schema->'attributes','[]'::jsonb)) a WHERE a->>'key'='transferCommissionKind');
  UPDATE app._schema SET schema=jsonb_set(schema,'{attributes}',coalesce(schema->'attributes','[]'::jsonb)||
   jsonb_build_array(jsonb_build_object('key','transferCommissionKs','type','bigint','status','available','required',false,'array',false,'min',0,'max',10000000,'default',null)))
   WHERE collection='RideOrder' AND NOT EXISTS(SELECT 1 FROM jsonb_array_elements(coalesce(schema->'attributes','[]'::jsonb)) a WHERE a->>'key'='transferCommissionKs');
 END IF;
END $$;
