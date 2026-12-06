// Privileged operator/migration tooling only. Never invoked by an HTTP request.
const qi=value=>'"'+value.replaceAll('"','""')+'"';
export async function provisionRuntimeRole(client,{database,owner,role,password}) {
  for(const value of [database,owner,role])if(!/^[a-z][a-z0-9_]{0,62}$/.test(value))throw Error('Invalid role/database identity');
  if(!['callme','callme_testing'].includes(database)&&!database.endsWith('_test'))throw Error('Database guard failed');
  if(!/^[a-f0-9]{64}$/.test(password))throw Error('Expected protected random runtime credential');
  const current=(await client.query('SELECT current_database() database,current_user owner')).rows[0];
  if(current.database!==database||current.owner!==owner)throw Error('Migration owner/database mismatch');
  await client.query('BEGIN');
  try {
    if(!(await client.query('SELECT 1 FROM pg_roles WHERE rolname=$1',[role])).rowCount)
      await client.query('CREATE ROLE '+qi(role)+' LOGIN');
    await client.query('ALTER ROLE '+qi(role)+" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT PASSWORD '"+password+"'");
    await client.query('GRANT CONNECT ON DATABASE '+qi(database)+' TO '+qi(role));
    for(const schema of ['app','public']){
      if(!(await client.query('SELECT 1 FROM pg_namespace WHERE nspname=$1',[schema])).rowCount)continue;
      await client.query('GRANT USAGE ON SCHEMA '+qi(schema)+' TO '+qi(role));
      await client.query('GRANT SELECT,INSERT,UPDATE,DELETE ON ALL TABLES IN SCHEMA '+qi(schema)+' TO '+qi(role));
      await client.query('GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA '+qi(schema)+' TO '+qi(role));
      await client.query('ALTER DEFAULT PRIVILEGES FOR ROLE '+qi(owner)+' IN SCHEMA '+qi(schema)+' GRANT SELECT,INSERT,UPDATE,DELETE ON TABLES TO '+qi(role));
      await client.query('ALTER DEFAULT PRIVILEGES FOR ROLE '+qi(owner)+' IN SCHEMA '+qi(schema)+' GRANT USAGE,SELECT ON SEQUENCES TO '+qi(role));
    }
    await client.query('REVOKE INSERT,UPDATE,DELETE ON schema_migrations FROM '+qi(role));
    // The optional console SQL endpoint switches down to this pre-provisioned
    // role. Its web process never creates roles or grants itself permissions.
    if(!(await client.query("SELECT 1 FROM pg_roles WHERE rolname='callme_console_ro'")).rowCount)
      await client.query('CREATE ROLE callme_console_ro NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS');
    for(const schema of ['app','public']){
      if(!(await client.query('SELECT 1 FROM pg_namespace WHERE nspname=$1',[schema])).rowCount)continue;
      await client.query('GRANT USAGE ON SCHEMA '+qi(schema)+' TO callme_console_ro');
      await client.query('GRANT SELECT ON ALL TABLES IN SCHEMA '+qi(schema)+' TO callme_console_ro');
      await client.query('ALTER DEFAULT PRIVILEGES FOR ROLE '+qi(owner)+' IN SCHEMA '+qi(schema)+' GRANT SELECT ON TABLES TO callme_console_ro');
    }
    await client.query('GRANT callme_console_ro TO '+qi(role));
    await client.query('COMMIT');
  }catch(error){await client.query('ROLLBACK').catch(()=>{});throw error;}
  return (await client.query('SELECT rolname,rolsuper,rolcreatedb,rolcreaterole,rolreplication,rolbypassrls FROM pg_roles WHERE rolname=$1',[role])).rows[0];
}
