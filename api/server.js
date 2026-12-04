'use strict';
const express = require('express');
const cors = require('cors');
const helmet = require('helmet');
const rateLimit = require('express-rate-limit');
const bcrypt = require('bcryptjs');
const jwt = require('jsonwebtoken');
const { Pool } = require('pg');

const required = ['DATABASE_URL', 'JWT_SECRET', 'ADMIN_PASSWORD'];
for (const key of required) if (!process.env[key]) throw new Error('Missing required environment variable: ' + key);
const app = express();
app.disable('x-powered-by');
app.use(helmet({ contentSecurityPolicy: false }));
app.use(cors({ origin: '*', methods: ['GET','POST','OPTIONS'], allowedHeaders: ['Content-Type','Authorization'] }));
app.use(express.json({ limit: '32kb' }));

const pool = new Pool({
  connectionString: process.env.DATABASE_URL,
  ssl: process.env.PGSSLMODE === 'require' ? { rejectUnauthorized: false } : undefined,
  max: 8,
  idleTimeoutMillis: 30000,
  connectionTimeoutMillis: 10000
});
const authLimiter = rateLimit({ windowMs: 15 * 60 * 1000, limit: 20, standardHeaders: true, legacyHeaders: false });
const norm = v => String(v || '').trim().toLocaleLowerCase('pt-BR');
const clean = v => String(v || '').trim();
const sign = user => jwt.sign({ sub: user.id, role: user.role, groupId: user.group_id || null, username: user.username }, process.env.JWT_SECRET, { expiresIn: '12h', issuer: 'grupo-assistencia-api' });

async function initDb() {
  await pool.query(`CREATE TABLE IF NOT EXISTS gga_groups (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name VARCHAR(120) NOT NULL UNIQUE,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
  )`);
  await pool.query(`CREATE TABLE IF NOT EXISTS gga_users (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    group_id UUID REFERENCES gga_groups(id) ON DELETE SET NULL,
    name VARCHAR(160) NOT NULL,
    username VARCHAR(60) NOT NULL,
    username_norm VARCHAR(60) NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    role VARCHAR(24) NOT NULL CHECK (role IN ('superadmin','group_admin','member')),
    status VARCHAR(16) NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','approved','rejected')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    approved_at TIMESTAMPTZ
  )`);
  const username = clean(process.env.ADMIN_USERNAME || 'admin');
  const existing = await pool.query('SELECT id FROM gga_users WHERE username_norm=$1', [norm(username)]);
  if (!existing.rowCount) {
    const hash = await bcrypt.hash(process.env.ADMIN_PASSWORD, 12);
    await pool.query(
      `INSERT INTO gga_users(name,username,username_norm,password_hash,role,status)
       VALUES($1,$2,$3,$4,'superadmin','approved')`,
      ['Administrador Principal', username, norm(username), hash]
    );
    console.log('Initial principal administrator created.');
  }
}

function requireAuth(req,res,next) {
  const token = String(req.headers.authorization || '').replace(/^Bearer\s+/i,'');
  if (!token) return res.status(401).json({ error: 'Sessão necessária.' });
  try {
    req.user = jwt.verify(token, process.env.JWT_SECRET, { issuer: 'grupo-assistencia-api' });
    return next();
  } catch (_) { return res.status(401).json({ error: 'Sessão expirada. Entre novamente.' }); }
}
function requireSuper(req,res,next) {
  if (req.user?.role !== 'superadmin') return res.status(403).json({ error: 'Acesso exclusivo do administrador principal.' });
  next();
}

app.get('/health', async (_req,res) => {
  try { await pool.query('SELECT 1'); res.json({ ok:true, database:'connected', service:'grupo-assistencia-api' }); }
  catch (_) { res.status(503).json({ ok:false, database:'unavailable' }); }
});
app.get('/api/groups', async (_req,res) => {
  try {
    const r = await pool.query('SELECT id,name FROM gga_groups WHERE active=TRUE ORDER BY name');
    res.json({ groups:r.rows });
  } catch (e) { console.error(e); res.status(503).json({ error:'Não foi possível carregar os grupos.' }); }
});
app.post('/api/auth/register', authLimiter, async (req,res) => {
  const name=clean(req.body.name), username=clean(req.body.username), password=String(req.body.password || ''), groupId=clean(req.body.groupId);
  if (name.length<3 || name.length>160 || username.length<3 || username.length>60 || !/^[\p{L}\p{N}_.-]+$/u.test(username) || password.length<8 || password.length>128 || !groupId)
    return res.status(400).json({ error:'Confira os dados. A senha deve ter pelo menos 8 caracteres.' });
  try {
    const g=await pool.query('SELECT id FROM gga_groups WHERE id=$1 AND active=TRUE',[groupId]);
    if (!g.rowCount) return res.status(400).json({ error:'Selecione um grupo válido.' });
    const hash=await bcrypt.hash(password,12);
    await pool.query(
      `INSERT INTO gga_users(group_id,name,username,username_norm,password_hash,role,status)
       VALUES($1,$2,$3,$4,$5,'member','pending')`,
      [groupId,name,username,norm(username),hash]
    );
    res.status(201).json({ ok:true, message:'Solicitação enviada. Aguarde a aprovação do administrador principal.' });
  } catch (e) {
    if (e.code==='23505') return res.status(409).json({ error:'Este nome de usuário já está cadastrado ou aguardando aprovação.' });
    console.error(e); res.status(503).json({ error:'Não foi possível enviar a solicitação agora.' });
  }
});
app.post('/api/auth/login', authLimiter, async (req,res) => {
  const username=norm(req.body.username), password=String(req.body.password || '');
  if (!username || !password) return res.status(400).json({ error:'Informe usuário e senha.' });
  try {
    const r=await pool.query(
      `SELECT u.id,u.name,u.username,u.password_hash,u.role,u.status,u.group_id,g.name AS group_name
       FROM gga_users u LEFT JOIN gga_groups g ON g.id=u.group_id WHERE u.username_norm=$1`,
      [username]
    );
    const user=r.rows[0];
    if (!user || !(await bcrypt.compare(password,user.password_hash))) return res.status(401).json({ error:'Usuário ou senha não conferem.' });
    if (user.status==='pending') return res.status(403).json({ error:'Seu cadastro está aguardando aprovação do administrador principal.' });
    if (user.status!=='approved') return res.status(403).json({ error:'Este cadastro não está autorizado.' });
    const token=sign(user);
    res.json({ token, user:{ id:user.id,name:user.name,username:user.username,role:user.role,groupId:user.group_id,groupName:user.group_name } });
  } catch (e) { console.error(e); res.status(503).json({ error:'Não foi possível verificar o acesso.' }); }
});
app.get('/api/auth/me', requireAuth, async (req,res) => {
  try {
    const r=await pool.query('SELECT id,name,username,role,group_id FROM gga_users WHERE id=$1 AND status=\'approved\'', [req.user.sub]);
    if (!r.rowCount) return res.status(401).json({ error:'Conta não autorizada.' });
    const u=r.rows[0]; res.json({ user:{id:u.id,name:u.name,username:u.username,role:u.role,groupId:u.group_id,groupName:u.group_name} });
  } catch (e) { console.error(e); res.status(503).json({ error:'Falha ao validar sessão.' }); }
});
app.get('/api/admin/requests', requireAuth, requireSuper, async (_req,res) => {
  try {
    const r=await pool.query(`SELECT u.id,u.name,u.username,u.created_at,g.name AS group_name
      FROM gga_users u JOIN gga_groups g ON g.id=u.group_id
      WHERE u.status='pending' ORDER BY u.created_at ASC`);
    res.json({ requests:r.rows });
  } catch (e) { console.error(e); res.status(503).json({ error:'Falha ao carregar solicitações.' }); }
});
app.post('/api/admin/requests/:id/approve', requireAuth, requireSuper, async (req,res) => {
  try {
    const r=await pool.query(`UPDATE gga_users SET status='approved',approved_at=NOW()
      WHERE id=$1 AND status='pending' RETURNING id`,[req.params.id]);
    if (!r.rowCount) return res.status(404).json({ error:'Solicitação não encontrada.' });
    res.json({ ok:true });
  } catch (e) { console.error(e); res.status(503).json({ error:'Falha ao aprovar cadastro.' }); }
});
app.post('/api/admin/requests/:id/reject', requireAuth, requireSuper, async (req,res) => {
  try {
    const r=await pool.query(`UPDATE gga_users SET status='rejected' WHERE id=$1 AND status='pending' RETURNING id`,[req.params.id]);
    if (!r.rowCount) return res.status(404).json({ error:'Solicitação não encontrada.' });
    res.json({ ok:true });
  } catch (e) { console.error(e); res.status(503).json({ error:'Falha ao recusar cadastro.' }); }
});
app.post('/api/admin/groups', requireAuth, requireSuper, async (req,res) => {
  const name=clean(req.body.name), adminName=clean(req.body.adminName), username=clean(req.body.username), password=String(req.body.password || '');
  if (name.length<2 || name.length>120) return res.status(400).json({ error:'Informe um nome de grupo válido.' });
  if ((adminName || username || password) && (adminName.length<3 || username.length<3 || password.length<8))
    return res.status(400).json({ error:'Para criar o administrador do grupo, informe nome, usuário e senha com pelo menos 8 caracteres.' });
  const client=await pool.connect();
  try {
    await client.query('BEGIN');
    const r=await client.query('INSERT INTO gga_groups(name) VALUES($1) RETURNING id,name',[name]);
    let admin=null;
    if (adminName && username && password) {
      const hash=await bcrypt.hash(password,12);
      const a=await client.query(
        `INSERT INTO gga_users(group_id,name,username,username_norm,password_hash,role,status)
         VALUES($1,$2,$3,$4,$5,'group_admin','approved') RETURNING id,name,username`,
        [r.rows[0].id,adminName,username,norm(username),hash]
      );
      admin=a.rows[0];
    }
    await client.query('COMMIT');
    res.status(201).json({ group:r.rows[0], admin });
  } catch(e) {
    await client.query('ROLLBACK');
    if(e.code==='23505') return res.status(409).json({ error:'Já existe um grupo ou nome de usuário cadastrado com esses dados.' });
    console.error(e); res.status(503).json({ error:'Não foi possível criar o grupo.' });
  } finally { client.release(); }
});
app.use((err,_req,res,_next)=>{ console.error(err); res.status(400).json({error:'Requisição inválida.'}); });
const port=process.env.PORT || 10000;
app.listen(port,'0.0.0.0',()=>{console.log('API listening on '+port);initDb().then(()=>console.log('Database schema ready')).catch(err=>console.error('Database initialization failed:',err.message));});
