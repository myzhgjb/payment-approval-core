const api = (p, o) => fetch(p, o).then(r => r.json().then(j => ({ok:r.ok, j})));
let current = null, dash = {};
const toast = m => { const t=document.getElementById('toast'); t.textContent=m; t.classList.add('show'); setTimeout(()=>t.classList.remove('show'),2600); };
const post = (p, body) => api(p, {method:'POST', headers:{'Content-Type':'application/json'}, body: body?JSON.stringify(body):'{}'});
const esc = s => String(s==null?'':s).replace(/[&<>]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;'}[c]));

function kpis(){
  const defs = [["total", "单据总数"], ["submitted", "已提交"], ["reviewing", "审批中"], ["paid", "已放款"]];
  document.getElementById('kpis').innerHTML = defs.map(([k,l])=>
    `<div class="kpi"><div class="label">${l}</div><div class="value">${dash[k]??0}</div></div>`).join('');
  document.getElementById('llmBadge').textContent = dash.llmEnabled ? 'AI 顾问 DeepSeek' : 'AI 顾问 本地降级';
  document.getElementById('cpBadge').textContent = '检查点 ' + (dash.checkpointRuns??0);
}
function tagOf(s){ const ok=["PAID", "REJECTED"], bad=["REJECTED"];
  const c = ok.includes(s)?'ok':bad.includes(s)?'bad':'warn'; return `<span class="tag ${c}">${esc(s)}</span>`; }

async function loadList(){
  const {j} = await api('/api/entities');
  const el = document.getElementById('list');
  if(!j.length){ el.innerHTML='<div class="empty">暂无单据，点右上角「一键造演示单」</div>'; return; }
  el.innerHTML = j.map(e=>`<div class="item ${current===e.payNo?'active':''}" onclick="pick('${e.payNo}')">
    <div class="no">${esc(e.payNo)}</div>
    <div class="meta"><span>${esc(e.payee)}</span>${tagOf(e.state)}</div></div>`).join('');
}
async function pick(no){
  current = no; await loadList();
  const {j} = await api('/api/entities/'+no);
  const e = j.entity, cps = j.checkpoints||[], aud = j.audit||[];
  const states = ["DRAFT", "SUBMITTED", "REVIEWING", "APPROVED", "REJECTED", "PAID"];
  const flow = states.map(s=>`<span class="step ${s===e.state?'cur':(states.indexOf(s)<states.indexOf(e.state)?'done':'')}">${esc(s)}</span>`).join('<span style="color:#b9c3d3">→</span>');
  const fields = [["payee", "收款方"], ["amountCents", "金额(分)"], ["purpose", "用途"], ["requiredLevels", "需审批级数"]].map(([k,l])=>`<div class="f"><div class="k">${l}</div><div class="v">${esc(e[k])}</div></div>`).join('');
  const dec = (e.decisions||[]).map(d=>`<li><span class="seq">${esc(d.decision)}</span>${esc(d.operator)} · ${esc(d.comment)}</li>`).join('') || '<li>暂无审批记录</li>';
  const cpl = cps.map(c=>`<li><span class="seq">#${c.seq}</span>${esc(c.step)} → ${esc(c.state)} <span style="margin-left:auto;color:#93a0b5">${esc(String(c.createdAt).slice(11,19))}</span></li>`).join('') || '<li>暂无检查点</li>';
  const aul = aud.slice().reverse().slice(0,8).map(a=>`<li><span class="seq">${esc(a.result)}</span>${esc(a.action)} · ${esc(a.actor)}</li>`).join('') || '<li>暂无审计事件</li>';
  document.getElementById('detail').innerHTML = `
    <div class="d-head"><div><h2>${esc(e.payNo)}</h2><div class="sub">付款单 · 状态 ${esc(e.state)} · 检查点第 ${e.cpSeq??0} 帧</div></div>${tagOf(e.state)}</div>
    <div class="grid2">${fields}</div>
    <div class="sec"><h3>状态机白名单（非法流转硬拦截）</h3><div class="flow">${flow}</div></div>
    <div class="actions">
      <button class="btn primary" onclick="act('advance')">推进下一步</button>
      <button class="btn" onclick="approve(true)">审批通过</button>
      <button class="btn" onclick="approve(false)">审批驳回</button>
      <button class="btn" onclick="act('execute')">放款</button>
      <button class="btn" onclick="act('execute-fail')">模拟失败</button>
      <button class="btn" onclick="act('crash')">模拟崩溃</button>
      <button class="btn" onclick="act('resume')">检查点恢复</button>
    </div>
    <div class="ai-card"><h3>AI 只读顾问（DeepSeek）</h3>
      <div class="src">模型仅生成风险提示，不参与金额/状态/审批决策</div>
      <pre id="aiText">点下方按钮获取建议…</pre>
      <div class="actions"><button class="btn small" onclick="advise()">获取 AI 建议</button></div></div>
    <div class="sec"><h3>审批决策流水</h3><ul class="timeline">${dec}</ul></div>
    <div class="sec"><h3>检查点回放（崩溃可恢复）</h3><ul class="timeline">${cpl}</ul></div>
    <div class="sec"><h3>审计日志</h3><ul class="timeline">${aul}</ul></div>`;
}
async function advise(){
  if(!current){ toast('请先选择单据'); return; }
  document.getElementById('aiText').textContent = '正在请求模型…';
  const {j} = await api('/api/entities/'+current+'/advise');
  document.getElementById('aiText').textContent = (j.text||'') + '\\n\\n[' + (j.source||'') + '] ' + (j.note||'');
}
async function act(kind){
  if(!current){ toast('请先选择单据'); return; }
  let url='/api/entities/'+current+'/'+kind, body=null;
  if(kind==='execute-fail'){ url='/api/entities/'+current+'/execute?fail=true'; }
  if(kind==='advance'){ body={actor:'工作台用户'}; }
  const {ok,j} = await post(url, body);
  toast(ok ? (j.message||'操作成功') : (j.message||'操作被拒绝'));
  await refresh(); if(current) await pick(current);
}
async function approve(pass){
  if(!current){ toast('请先选择单据'); return; }
  const {ok,j} = await post('/api/entities/'+current+'/approve', {actor:'复核员',comment:pass?'材料核对无误':'材料不齐，退回',pass});
  toast(ok ? (pass?'审批通过':'已驳回') : (j.message||'当前状态不允许审批'));
  await refresh(); if(current) await pick(current);
}
async function refresh(){ const {j} = await api('/api/dashboard'); dash=j; kpis(); await loadList(); }
document.getElementById('btnSeed').onclick = async()=>{ const {ok,j}=await post('/api/seed'); toast(ok?('已生成 '+j.created+' 张演示单'):'失败'); current=null; await refresh(); };
document.getElementById('btnReset').onclick = async()=>{ await post('/api/reset'); current=null; document.getElementById('detail').innerHTML='<div class="empty big"><p>已重置</p></div>'; await refresh(); };
document.getElementById('btnNew').onclick = async()=>{ const {ok,j}=await post('/api/entities', {"payee":"华辰电子","amountCents":580000,"purpose":"设备采购尾款","requiredLevels":3}); toast(ok?'已新建':'失败'); await refresh(); if(ok) await pick(j.entity.payNo); };
refresh();

// AUTO_DEMO
if(location.search.indexOf("demo")>=0){setTimeout(()=>{const b=document.getElementById("btnSeed");if(b)b.click();},300);setTimeout(()=>{const it=document.querySelector(".item");if(it)it.click();},1800);}
