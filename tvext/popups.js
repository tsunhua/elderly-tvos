// Auto-remove pop-ups (login / VIP promos / app-download / full-screen masks) on video sites.
(()=>{
 if(location.hostname==='localhost')return;
 const KW=/登录|开通会员|会员特惠|首月|新客|立即领取|领取|红包|福利|优惠|下载|客户端|扫码|打开\s?APP|App|APP|广告|限时|关闭广告|升级|推送|通知|订阅|开启/;
 const CLS=/(pop(up)?|modal|dialog|dlg|mask|overlay|login|layer|promo|guide|float|toast|banner-ad|ad-)/i;
 const CLOSE=/(close|cancel|dismiss|guanbi|icon-x|btn-x|shut)/i;
 const vw=()=>innerWidth,vh=()=>innerHeight;
 function hasVideo(e){return e.tagName==='VIDEO'||!!e.querySelector('video,canvas')}
 function bad(e){
  if(e===document.body||e===document.documentElement||hasVideo(e))return false;
  const cs=getComputedStyle(e);
  if(cs.position!=='fixed'||cs.display==='none'||cs.visibility==='hidden')return false;
  const r=e.getBoundingClientRect();if(r.width<60||r.height<40)return false;
  const area=r.width*r.height/(vw()*vh());
  const z=parseInt(cs.zIndex)||0;
  const txt=(e.innerText||'').slice(0,300),idc=(e.id+' '+e.className);
  if(r.top<70&&r.height<120&&area<.3)return false;           // top header bar
  if(r.left<5&&r.width<vw()*.2&&r.height>vh()*.6)return false; // side navigation
  if(area>.6&&(KW.test(txt)||CLS.test(idc)||z>=1000))return true; // full-screen mask
  if(area<=.6&&z>=10&&(KW.test(txt)||CLS.test(idc)))return true;  // floating card
  return false;
 }
 function sweep(){
  try{
   for(const e of document.querySelectorAll('body *')){
    if(e.dataset&&e.dataset.tvx)continue;
    const cs=getComputedStyle(e);if(cs.position!=='fixed')continue;
    if(bad(e)){
     const b=[...e.querySelectorAll('[class*=close],[class*=Close],[class*=cancel],[id*=close],[aria-label*=close],[title*=关闭]')].find(x=>CLOSE.test(x.className+x.id)||/关闭/.test(x.title||''));
     if(b)try{b.click()}catch(_){}
     e.style.setProperty('display','none','important');e.dataset.tvx=1;
     document.body.style.setProperty('overflow','auto','important');document.documentElement.style.setProperty('overflow','auto','important');
    }
   }
  }catch(_){}
 }
 let t=0;const go=()=>{if(t)return;t=setTimeout(()=>{t=0;sweep()},400)};
 new MutationObserver(go).observe(document.documentElement,{childList:true,subtree:true});
 setInterval(sweep,2500);go();
})();
