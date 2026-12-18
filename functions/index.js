const {onRequest}=require('firebase-functions/v2/https')
const {defineSecret}=require('firebase-functions/params')
const {initializeApp}=require('firebase-admin/app')
const {getAuth}=require('firebase-admin/auth')
const {getFirestore}=require('firebase-admin/firestore')
const {modelFor,payload,nextUsage}=require('./policy')
initializeApp()
const secret=defineSecret('GEMINI_API_KEY')
exports.medpulseAI=onRequest({region:'asia-south1',secrets:[secret],maxInstances:3,timeoutSeconds:60},async(req,res)=>{
  res.set('Cache-Control','no-store')
  const model=modelFor(req.path)
  if(req.method!=='POST' || !model || !req.is('application/json')) return res.sendStatus(400)
  if(req.rawBody.length>5*1024*1024) return res.sendStatus(413)
  const token=req.get('Authorization')?.match(/^Bearer (\S+)$/)?.[1]
  if(!token) return res.sendStatus(401)
  const user=await getAuth().verifyIdToken(token,true).catch(()=>null)
  if(!user || user.firebase.sign_in_provider==='anonymous') return res.sendStatus(401)
  const data=payload(req.body)
  if(!data) return res.sendStatus(400)
  try {
    const db=getFirestore()
    const personal=db.collection('ai_usage').doc(user.uid)
    const global=db.doc('ai_limits/daily')
    const day=new Date().toISOString().slice(0,10)
    const permitted=await db.runTransaction(async tx=>{
      const [a,b]=await tx.getAll(personal,global)
      const individual=nextUsage(a.data(),day,10)
      const total=nextUsage(b.data(),day,300)
      if(!individual || !total) return false
      tx.set(personal,individual)
      tx.set(global,total)
      return true
    })
    if(!permitted) return res.sendStatus(429)
    const response=await fetch('https://generativelanguage.googleapis.com/v1beta/models/'+model+':generateContent',{
      method:'POST', redirect:'error', signal:AbortSignal.timeout(45000),
      headers:{'content-type':'application/json','x-goog-api-key':secret.value()},
      body:JSON.stringify(data)
    })
    if(!response.ok) return res.sendStatus(response.status===429?429:502)
    res.json(await response.json())
  } catch { res.sendStatus(503) }
})
