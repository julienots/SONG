(function(root){
'use strict';
const clamp=(v,a,b)=>Math.max(a,Math.min(b,v));
const presets=[
['Pluie douce','Nature','noise',2200,0,0.8,0.8,0.30],
['Vent forestier','Nature','pink',600,0,1.2,1.2,0.5],
['Océan','Nature','brown',450,0,1.5,2,0.55],
['Orage lointain','Nature','brown',130,0,0.15,3,0.7],
['Ruisseau','Nature','pink',3400,0,0.4,0.5,0.5],
['Feu de cheminée','Nature','crackle',1800,0,.2,.4,.6],
['Insectes nocturnes','Nature','chirp',4200,-600,.04,.16,.3],
['Goutte','Nature','sine',900,-700,.005,.24,.55],
['Impact cinématique','Cinéma','brown',200,-80,.005,.8,.8],
['Whoosh','Cinéma','noise',4200,-3800,.24,.45,.6],
['Riser','Cinéma','saw',100,1250,.7,.15,.4],
['Drone inquiétant','Cinéma','sine',55,5,1.8,1.8,.65],
['Pulsation','Cinéma','pulse',80,0,.04,.25,.6],
['Cloche','Musique','bell',440,0,.005,1.4,.6],
['Pad chaud','Musique','pad',110,0,1.2,1.5,.55],
['Basse','Musique','triangle',65,-4,.02,.25,.7],
['Kick','Musique','sine',150,-105,.003,.22,.85],
['Hi-hat','Musique','noise',8500,0,.001,.12,.4],
['Laser arcade','Interface','square',1200,-1000,.003,.2,.4],
['Validation','Interface','sine',500,420,.015,.15,.5],
['Notification','Interface','bell',740,0,.01,.3,.5],
['Erreur douce','Interface','triangle',330,-160,.02,.18,.45],
['Radio statique','Texture','noise',3500,0,.04,.12,.4],
['Machine','Texture','pulse',90,0,.06,.2,.5],
['Bruit rose','Texture','pink',8000,0,.3,.3,.4],
['Bruit blanc','Texture','noise',12000,0,.3,.3,.35]
].map(([name,category,type,freq,sweep,attack,release,gain])=>({name,category,type,freq,sweep,attack,release,gain,start:0,length:category==='Nature'||category==='Texture'||type==='pad'||name.includes('Drone')?8:1,pan:0,repeat:1,interval:1,seed:1234,mod:0,delay:0,cutoff:12000,mute:false}));
function layer(p){return {...p,id:Date.now().toString(36)+Math.random().toString(36).slice(2,8)}}
function clean(p){if(!p||typeof p!=='object'||!Array.isArray(p.layers)||p.layers.length>12)throw Error('Projet invalide');let num=(v,d,min,max)=>typeof v==='number'&&Number.isFinite(v)?clamp(v,min,max):d;return {version:1,name:String(p.name||'Composition').slice(0,100),duration:num(p.duration,8,1,60),volume:num(p.volume,.7,0,1),normalize:!!p.normalize,loop:!!p.loop,sampleRate:[22050,44100,48000].includes(p.sampleRate)?p.sampleRate:44100,layers:p.layers.map((l,i)=>{if(!l||!presets.some(q=>q.type===l.type))throw Error('Couche inconnue');return {id:String(i),name:String(l.name||'Couche').slice(0,80),type:l.type,freq:num(l.freq,440,20,16000),sweep:num(l.sweep,0,-16000,16000),gain:num(l.gain,.5,0,1),pan:num(l.pan,0,-1,1),start:num(l.start,0,0,60),length:num(l.length,1,.05,60),attack:num(l.attack,.02,0,10),release:num(l.release,.2,0,10),repeat:Math.round(num(l.repeat,1,1,24)),interval:num(l.interval,1,.1,60),seed:Math.round(num(l.seed,1234,1,2147483647)),mod:num(l.mod,0,0,1),delay:num(l.delay,0,0,.8),cutoff:num(l.cutoff,12000,30,20000),mute:!!l.mute};})}}
function render(input,rate){
const p=clean(input);rate=rate||p.sampleRate;let n=Math.round(p.duration*rate),left=new Float32Array(n),right=new Float32Array(n);
for(const l of p.layers){if(l.mute||!l.gain)continue;let seed=l.seed|0,random=()=>{seed^=seed<<13;seed^=seed>>>17;seed^=seed<<5;return (seed>>>0)/2147483648-1;};
const a=Math.cos((l.pan+1)*Math.PI/4)*l.gain,b=Math.sin((l.pan+1)*Math.PI/4)*l.gain;
const low=1-Math.exp(-2*Math.PI*Math.min(l.cutoff,rate*.45)/rate);
for(let k=0;k<l.repeat;k++){let start=Math.round((l.start+k*l.interval)*rate),len=Math.min(n-start,Math.round(l.length*rate));if(len<1)continue;let phase=0,filtered=0,pink=0,brown=0,crackle=0;let attack=Math.min(l.attack,l.length*.5),release=Math.min(l.release,l.length*.9);
for(let j=0;j<len;j++){let t=j/rate,progress=t/l.length,hz=clamp(l.freq+l.sweep*progress,20,rate*.44);phase=(phase+hz/rate)%1;let y=0,noise=random();
switch(l.type){case 'noise':y=noise;break;case 'pink':pink=.96*pink+.04*noise;y=pink*4;break;case 'brown':brown=clamp(.997*brown+.025*noise,-1,1);y=brown;break;case 'crackle':crackle=(noise>.985?noise*.8:crackle*.91);y=crackle+noise*.12;break;case 'sine':y=Math.sin(phase*6.2831853);break;case 'triangle':y=1-4*Math.abs(phase-.5);break;case 'square':y=phase<.5?.7:-.7;break;case 'saw':y=phase*2-1;break;case 'pulse':y=Math.sin(phase*6.2831853)*Math.pow(Math.max(0,Math.sin(t*7)),3);break;case 'bell':y=(Math.sin(phase*6.2831853)+.45*Math.sin(t*hz*2.71*6.2831853))/1.45*Math.exp(-t*2);break;case 'pad':y=(Math.sin(t*hz*6.2831853)+.6*Math.sin(t*hz*1.5*6.2831853)+.4*Math.sin(t*hz*2.01*6.2831853))/2;break;case 'chirp':y=Math.sin(phase*6.2831853)*Math.pow(Math.max(0,Math.sin(t*14)),9);break;}
filtered+=low*(y-filtered);let env=Math.min(1,attack?t/attack:1,release?(l.length-t)/release:1);env=Math.max(0,env);let signal=filtered*env*(1-l.mod*.5+l.mod*.5*Math.sin(t*6.283));let i=start+j;left[i]+=signal*a;right[i]+=signal*b;if(l.delay){let d=i+Math.floor(rate*.22);if(d<n){left[d]+=signal*b*l.delay;right[d]+=signal*a*l.delay;}}}
}}
let peak=0;for(let i=0;i<n;i++)peak=Math.max(peak,Math.abs(left[i]),Math.abs(right[i]));const scale=p.volume*(p.normalize&&peak>0?.95/peak:1);let clipped=0;for(let i=0;i<n;i++){left[i]*=scale;right[i]*=scale;if(Math.abs(left[i])>1||Math.abs(right[i])>1)clipped++;left[i]=clamp(left[i],-1,1);right[i]=clamp(right[i],-1,1);}return {left,right,rate,peak,clipped};
}
function wav({left,right,rate}){let n=left.length,buf=new ArrayBuffer(44+n*4),v=new DataView(buf);let tag=(i,s)=>[...s].forEach((c,j)=>v.setUint8(i+j,c.charCodeAt(0)));tag(0,'RIFF');v.setUint32(4,36+n*4,true);tag(8,'WAVE');tag(12,'fmt ');v.setUint32(16,16,true);v.setUint16(20,1,true);v.setUint16(22,2,true);v.setUint32(24,rate,true);v.setUint32(28,rate*4,true);v.setUint16(32,4,true);v.setUint16(34,16,true);tag(36,'data');v.setUint32(40,n*4,true);for(let i=0;i<n;i++){v.setInt16(44+i*4,Math.round(clamp(left[i],-1,1)*32767),true);v.setInt16(46+i*4,Math.round(clamp(right[i],-1,1)*32767),true)}return buf;}
root.SC={presets,layer,clean,render,wav};if(typeof module!=='undefined')module.exports=root.SC;
})(typeof window==='undefined'?globalThis:window);