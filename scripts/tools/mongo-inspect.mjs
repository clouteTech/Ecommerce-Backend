import { MongoClient } from 'mongodb'
const uri = process.env.MONGO_URI || 'mongodb://localhost:27017'
const db = process.argv[2]
const c = new MongoClient(uri, { serverSelectionTimeoutMS: 4000 })
try {
  await c.connect(); const d = c.db(db); const out = {}
  for (const col of await d.listCollections().toArray()) {
    const idx = await d.collection(col.name).indexes()
    out[col.name] = { validator: !!(col.options && col.options.validator), indexes: idx.map(i => ({ name: i.name, key: i.key, unique: !!i.unique })) }
  }
  console.log(JSON.stringify(out))
} catch (e) { console.error('ERR ' + e.message); process.exit(2) } finally { await c.close() }