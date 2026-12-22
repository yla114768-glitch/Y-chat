(function(){
  const style=document.createElement('style');
  style.textContent=`
    #aiRow{cursor:pointer}
    #aiMsgs{flex:1;overflow:auto;padding:12px}
    .aiTyping{color:#a78bfa;font-style:italic}
  `;
  document.head.appendChild(style);

  const row=document.createElement('div');
  row.className='row';
  row.id='aiRow';
  row.innerHTML='<div class="avatar">🤖</div>'+
    '<div class="grow"><b>Y AI</b><br>'+
    '<small style="color:#a78bfa">اسألني أي حاجة</small></div>'+
    '<button>دردشة</button>';
  row.onclick=openAI;

  const screen=document.createElement('div');
  screen.id='aiScreen';
  screen.className='overlay';
  screen.innerHTML=
    '<header>'+
      '<button onclick="closeAI()">➜</button>'+
      '<div class="avatar">🤖</div>'+
      '<b style="font-size:19px;color:#fff">Y AI</b>'+
      '<button onclick="clearAI()">🗑️</button>'+
    '</header>'+
    '<div id="aiMsgs"></div>'+
    '<div id="bar">'+
      '<input id="aiText" placeholder="اسأل Y AI..." '+
        'onkeydown="if(event.key===\'Enter\')sendAI()">'+
      '<button onclick="sendAI()">➤</button>'+
    '</div>';
  document.body.appendChild(screen);

  function place(){
    const chats=document.getElementById('pChats');
    const results=document.getElementById('results');
    if(chats&&results&&!document.getElementById('aiRow')){
      chats.insertBefore(row,results);
    }
  }
  place();
  setInterval(place,2000);

  let history=[];
  try{ history=JSON.parse(localStorage.getItem('yAiMsgs')||'[]'); }catch(e){}

  function escAI(s){
    return String(s||'').replace(/[&<>"']/g,c=>(
      {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]
    ));
  }

  function drawAI(typing){
    const box=document.getElementById('aiMsgs');
    box.innerHTML=history.map(m=>
      '<div class="msg '+(m.role==='user'?'me':'other')+'">'+
      escAI(m.content).replace(/\n/g,'<br>')+'</div>'
    ).join('')+(typing?'<div class="msg other aiTyping">بيفكر...</div>':'');
    if(!history.length&&!typing){
      box.innerHTML='<div class="empty">أهلًا بيك 👋<br>اسألني أي حاجة</div>';
    }
    box.scrollTop=box.scrollHeight;
  }

  window.openAI=function(){
    screen.classList.add('on');
    drawAI(false);
  };
  window.closeAI=function(){
    screen.classList.remove('on');
  };
  window.clearAI=function(){
    history=[];
    localStorage.removeItem('yAiMsgs');
    drawAI(false);
  };

  window.sendAI=async function(){
    const inp=document.getElementById('aiText');
    const t=inp.value.trim();
    if(!t) return;
    inp.value='';
    history.push({role:'user',content:t});
    drawAI(true);

    const messages=[
      {role:'system',content:'انت Y AI، مساعد ذكاء اصطناعي في تطبيق Y chat. '+
        'رد بنفس لغة المستخدم، ولو بيكلمك مصري رد بالمصري. '+
        'خليك ودود ومختصر على قد السؤال.'}
    ].concat(history.slice(-12));

    try{
      const r=await fetch('https://text.pollinations.ai/openai',{
        method:'POST',
        headers:{'Content-Type':'application/json'},
        body:JSON.stringify({model:'openai',messages:messages})
      });
      const data=await r.json();
      const reply=data.choices[0].message.content;
      history.push({role:'assistant',content:reply});
    }catch(e){
      try{
        const r2=await fetch('https://text.pollinations.ai/'+
          encodeURIComponent(t)+'?model=openai');
        const reply2=await r2.text();
        history.push({role:'assistant',content:reply2});
      }catch(e2){
        history.push({role:'assistant',
          content:'معلش، الاتصال وقع. جرّب تاني كمان شوية 🙏'});
      }
    }
    localStorage.setItem('yAiMsgs',JSON.stringify(history.slice(-50)));
    drawAI(false);
  };
})();
