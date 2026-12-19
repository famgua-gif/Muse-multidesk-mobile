package id.muse.multidesk;

import org.json.JSONObject;

// Injected page scripts. The selectors are intentionally heuristic: muse's
// notification panel and composer markup are not part of a public API, so each
// script matches a family of labels/roles and fails closed (reports nothing)
// instead of clicking unknown buttons.
final class Scripts {
  private Scripts() {
  }

  private static final String HELPERS =
      "function vis(el){try{var r=el.getBoundingClientRect();return r.width>0&&r.height>0;}catch(e){return false;}}"
      + "function norm(s){return (s||'').replace(/\\s+/g,' ').trim();}"
      + "var APPROVE=/^(approve|allow|izinkan|setujui|accept|authorize|grant( access)?|give access|setujui akses|izinkan akses)\\b/i;"
      + "var REQ=/(approv|allow|izinkan|setujui|access|akses|permission|izin|request|minta|authorize|connect|sambung|invite|undang)/i;"
      + "var CTX='li,[role=\"listitem\"],[class*=\"notif\" i],[class*=\"request\" i],[class*=\"approv\" i],[class*=\"access\" i],[class*=\"card\" i],[class*=\"invite\" i]';";

  // Returns {items:[{title,label,url}], bellHref, clickedBell}. When autoBell is
  // true and no request is visible, it resolves a notification link or clicks a
  // notification bell button once, so the sync pass can scan the opened panel.
  static String scan(boolean autoBell) {
    return "(function(){"
        + "var AUTO=" + autoBell + ";"
        + "try{"
        + HELPERS
        + "var items=[],seen={};"
        + "var nodes=document.querySelectorAll('button,[role=\"button\"],a');"
        + "for(var i=0;i<nodes.length;i++){"
        + "  var n=nodes[i];"
        + "  if(!vis(n)||n.disabled)continue;"
        + "  var label=norm(n.innerText||n.getAttribute('aria-label')||n.title||'');"
        + "  if(!label||label.length>32||!APPROVE.test(label))continue;"
        + "  var ctx=n.closest(CTX);"
        + "  if(!ctx)continue;"
        + "  var text=norm(ctx.innerText||'');"
        + "  if(!text||!REQ.test(text))continue;"
        + "  var key=text+'|'+label;"
        + "  if(seen[key])continue;"
        + "  seen[key]=1;"
        + "  items.push({title:text.slice(0,240),label:label,url:location.href});"
        + "  if(items.length>=30)break;"
        + "}"
        + "var bellHref='',clickedBell=false;"
        + "if(items.length===0){"
        + "  var links=document.querySelectorAll('a[href*=\"notif\" i],a[href*=\"inbox\" i],a[href*=\"request\" i],a[href*=\"activity\" i]');"
        + "  for(var j=0;j<links.length;j++){"
        + "    var a=links[j];"
        + "    if(!vis(a))continue;"
        + "    var h=a.getAttribute('href')||'';"
        + "    if(!h||h.indexOf('javascript')===0||h===location.pathname+location.search)continue;"
        + "    bellHref=h;break;"
        + "  }"
        + "  if(!bellHref&&AUTO){"
        + "    var btn=document.querySelector('button[aria-label*=\"notif\" i],button[aria-label*=\"notification\" i],[data-testid*=\"notif\" i],button[title*=\"notif\" i]');"
        + "    if(btn&&vis(btn)&&!btn.disabled){"
        + "      var mark=location.href+'|'+norm(btn.innerText||btn.getAttribute('aria-label')||'');"
        + "      try{if(sessionStorage.getItem('muse_bell_clicked')!==mark){sessionStorage.setItem('muse_bell_clicked',mark);btn.click();clickedBell=true;}}catch(e){}"
        + "    }"
        + "  }"
        + "}"
        + "return {items:items,bellHref:bellHref,clickedBell:clickedBell};"
        + "}catch(e){return {items:[],bellHref:'',clickedBell:false,err:String(e)};}"
        + "})()";
  }

  // Clicks every matching approve/allow control, then repeats once after a short
  // beat to catch a confirmation dialog that opens on the first click.
  static String approve() {
    return "(function(){"
        + "try{"
        + HELPERS
        + "function hit(){"
        + "  var count=0;"
        + "  var nodes=document.querySelectorAll('button,[role=\"button\"],a');"
        + "  for(var i=0;i<nodes.length;i++){"
        + "    var n=nodes[i];"
        + "    if(!vis(n)||n.disabled)continue;"
        + "    var label=norm(n.innerText||n.getAttribute('aria-label')||n.title||'');"
        + "    if(!label||label.length>32||!APPROVE.test(label))continue;"
        + "    var ctx=n.closest(CTX);"
        + "    if(!ctx)continue;"
        + "    if(!REQ.test(ctx.innerText||''))continue;"
        + "    try{n.click();count++;}catch(e){}"
        + "  }"
        + "  return count;"
        + "}"
        + "var first=hit();"
        + "setTimeout(hit,800);"
        + "return first;"
        + "}catch(e){return 0;}"
        + "})()";
  }

  private static final String CHAT_HELPERS =
      "function vis(el){try{var r=el.getBoundingClientRect();return r.width>0&&r.height>0;}catch(e){return false;}}"
      + "function pick(){"
      + "  var best=null,bestScore=0;"
      + "  var all=document.querySelectorAll('div,main,section,article,ul,ol');"
      + "  for(var i=0;i<all.length;i++){"
      + "    var el=all[i];"
      + "    if(!vis(el))continue;"
      + "    var cs=null;try{cs=getComputedStyle(el);}catch(e){}"
      + "    if(!cs)continue;"
      + "    var oy=cs.overflowY||'';"
      + "    if(!(oy==='auto'||oy==='scroll'||oy==='overlay'))continue;"
      + "    if(el.scrollHeight>el.clientHeight+40){"
      + "      var score=(el.innerText||'').length;"
      + "      if(score>bestScore){best=el;bestScore=score;}"
      + "    }"
      + "  }"
      + "  if(!best)best=document.querySelector('main')||document.body;"
      + "  return best;"
      + "}";

  // Fills the chat composer and submits text. Returns {ok, err}. The current
  // conversation text is snapshotted on window for poll().
  static String send(String text) {
    String lit = JSONObject.quote(text == null ? "" : text);
    return "(function(text){"
        + "try{"
        + CHAT_HELPERS
        + "var chat=pick();"
        + "window.__museChatEl=chat;"
        + "window.__museChatBase=chat.innerText||'';"
        + "window.__museLastDelta='';"
        + "window.__museStable=0;"
        + "var cands=document.querySelectorAll('textarea,[contenteditable=\"true\"],[role=\"textbox\"]');"
        + "var box=null;"
        + "for(var i=cands.length-1;i>=0;i--){var c=cands[i];if(vis(c)&&!c.disabled&&!c.readOnly&&!c.getAttribute('aria-disabled')){box=c;break;}}"
        + "if(!box)return {ok:false,err:'composer not found'};"
        + "box.focus();"
        + "var tag=box.tagName.toLowerCase();"
        + "if(tag==='textarea'||tag==='input'){"
        + "  var proto=tag==='textarea'?window.HTMLTextAreaElement.prototype:window.HTMLInputElement.prototype;"
        + "  try{Object.getOwnPropertyDescriptor(proto,'value').set.call(box,text);}catch(e){box.value=text;}"
        + "}else{"
        + "  try{var r=document.createRange();r.selectNodeContents(box);var sel=window.getSelection();sel.removeAllRanges();sel.addRange(r);}catch(e){}"
        + "  try{document.execCommand('insertText',false,text);}catch(e){}"
        + "  if((box.innerText||'').trim().length===0)box.textContent=text;"
        + "}"
        + "try{box.dispatchEvent(new InputEvent('input',{bubbles:true,cancelable:true,inputType:'insertText',data:text}));}catch(e){box.dispatchEvent(new Event('input',{bubbles:true}));}"
        + "box.dispatchEvent(new Event('change',{bubbles:true}));"
        + "var sent=false;"
        + "var btns=document.querySelectorAll('button,[role=\"button\"]');"
        + "for(var j=btns.length-1;j>=0;j--){"
        + "  var b=btns[j];"
        + "  if(!vis(b)||b.disabled)continue;"
        + "  var lbl=((b.innerText||'')+' '+(b.getAttribute('aria-label')||'')+' '+(b.getAttribute('data-testid')||'')+' '+(b.title||'')).toLowerCase();"
        + "  if(/send|kirim|submit|arrow.?up/.test(lbl)||b.type==='submit'){try{b.click();sent=true;break;}catch(e){}}"
        + "}"
        + "if(!sent){"
        + "  box.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));"
        + "  box.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));"
        + "}"
        + "return {ok:true};"
        + "}catch(e){return {ok:false,err:String(e)};}"
        + "})(" + lit + ")";
  }

  // Diffs the conversation container against the snapshot taken by send().
  // done=true once the visible delta has stopped changing for ~3 polls.
  static String poll(String userText) {
    String lit = JSONObject.quote(userText == null ? "" : userText);
    return "(function(userText){"
        + "try{"
        + CHAT_HELPERS
        + "var el=window.__museChatEl;"
        + "if(!el||!document.contains(el)){el=pick();window.__museChatEl=el;}"
        + "var base=window.__museChatBase||'';"
        + "var cur=el.innerText||'';"
        + "if(cur.length<base.length)base='';"
        + "var p=0,n=Math.min(base.length,cur.length);"
        + "while(p<n&&base.charCodeAt(p)===cur.charCodeAt(p))p++;"
        + "var delta=cur.slice(p);"
        + "if(delta.length<1)return {done:false,text:''};"
        + "if(delta===window.__museLastDelta){window.__museStable=(window.__museStable||0)+1;}else{window.__museStable=0;window.__museLastDelta=delta;}"
        + "var u=(userText||'').trim();"
        + "var lines=delta.split('\\n').map(function(s){return s.trim();}).filter(function(s){"
        + "  if(!s)return false;"
        + "  if(/^(copy|salin|edit|regenerate|ulangi|share|bagikan|like|dislike|report|stop( generating)?|send|kirim|good response|bad response)$/i.test(s))return false;"
        + "  if(u&&s===u.slice(0,40))return false;"
        + "  return true;"
        + "});"
        + "var clean=lines.join('\\n').trim();"
        + "if(u){"
        + "  if(clean===u)clean='';"
        + "  else if(clean.indexOf(u)===0)clean=clean.slice(u.length).trim();"
        + "}"
        + "var done=(window.__museStable||0)>=3&&clean.length>0;"
        + "return {done:done,text:clean};"
        + "}catch(e){return {done:false,text:'',err:String(e)};}"
        + "})(" + lit + ")";
  }
}
