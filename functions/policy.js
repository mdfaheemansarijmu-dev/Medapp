const models = new Set(['gemini-2.5-flash','gemini-2.5-flash-lite','gemini-3.1-flash-lite-preview','gemini-3.5-flash','gemini-3.1-pro-preview'])
function modelFor(path) {
  const id = /^\/v1beta\/models\/([a-z0-9.-]+):generateContent$/.exec(path)?.[1]
  return models.has(id) ? id : null
}
function payload(body) {
  if(!Array.isArray(body?.contents) || !body.contents.length || body.contents.length>20) return null
  const config=body.generationConfig || {}
  return {contents:body.contents,systemInstruction:body.systemInstruction,
    generationConfig:{temperature:config.temperature,responseMimeType:config.responseMimeType,
      maxOutputTokens:Math.min(8192,Math.max(1,Number(config.maxOutputTokens)||4096))}}
}
function nextUsage(previous,day,limit) {
  const count=previous?.day===day ? previous.count : 0
  return count>=limit ? null : {day,count:count+1}
}
module.exports={modelFor,payload,nextUsage}
