// Startup configuration checks specific to Mingalarpar (Call Me additionally pins its primary DB and API origin).
export function assertPrimaryConfiguration(env=process.env){
 if(!env.DATABASE_URL)throw new Error('DATABASE_URL is required; there is no reference-database fallback');
}
