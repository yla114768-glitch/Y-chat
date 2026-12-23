
<script>
// زرار الرجوع للمكالمة
var backCallBtn=document.createElement('button');
backCallBtn.textContent='📞';
backCallBtn.style.cssText='position:fixed;bottom:100px;left:14px;width:56px;height:56px;border-radius:50%;background:#16a34a;font-size:24px;z-index:30;display:none;box-shadow:0 4px 14px rgba(0,0,0,.5)';
backCallBtn.onclick=function(){
  var cs=document.getElementById('callScreen');
  cs.classList.remove('mini');
  cs.classList.add('on');
};
document.body.appendChild(backCallBtn);
setInterval(function(){
  var cs=document.getElementById('callScreen');
  var show=(typeof inCall!=='undefined'&&inCall)&&(cs.classList.contains('mini')||!cs.classList.contains('on'));
  backCallBtn.style.display=show?'block':'none';
},500);
</script>
