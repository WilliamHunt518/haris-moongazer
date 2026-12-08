// Off-screen play for the Relay Rescue video (relay.js): a simple strategic and tactical player that act through the
// same /strattac/action endpoint as the browser, so the game keeps moving while the camera is on the other screen.
// Missions and requests listed in `manual` are left to the on-screen script.
const TYPES=['Fast','Camera','Lifter','Medic'];
class Bot{
  constructor(base,room){this.base=base;this.room=room;this.manual={strategic:new Set(),tactical:new Set(),requests:new Set()};this.sig={};this.asked=new Set();this.on={strategic:true,tactical:true};}
  async state(role){return (await fetch(`${this.base}/strattac/state?room=${this.room.roomId}&token=${this.room.tokens[role]}`)).json();}
  async act(role,a){const r=await fetch(this.base+'/strattac/action',{method:'POST',headers:{'content-type':'application/json'},
    body:JSON.stringify(Object.assign({room:this.room.roomId,token:this.room.tokens[role]},a))});return r.json();}
  async step(){
    const s=await this.state('strategic');if(s.phase!=='playing')return s;
    if(this.on.strategic)await this.strategic(s);
    if(this.on.tactical)await this.tactical(await this.state('tactical'));
    return s;
  }
  async strategic(s){
    const hub={};for(const t of TYPES)hub[t]=s.drones.filter(d=>d.type===t&&d.state==='hub').length;
    for(const r of s.requests.filter(r=>r.status==='open'&&!this.manual.requests.has(r.id)&&!this.manual.strategic.has(r.missionId))){
      const c=s.drones.filter(d=>d.type===r.type&&d.owner==='strategic'&&(d.state==='hub'||d.purpose==='to_hub'));
      if(c.length){await this.act('strategic',{type:'DUO_DISPATCH',missionId:r.missionId,droneIds:[c[0].id],requestId:r.id});return;}
    }
    for(const m of s.missions.filter(m=>m.status==='waiting'&&!this.manual.strategic.has(m.id))){
      if(s.t-m.arrivalTime<4)continue;
      const counts={};let n=0;
      for(const t of TYPES){let want=0;for(const k of m.tasks)want=Math.max(want,(k.need[t]||0));counts[t]=Math.min(want,hub[t]);n+=counts[t];}
      if(n){await this.act('strategic',{type:'DUO_DISPATCH',missionId:m.id,counts});return;}
    }
  }
  async tactical(s){
    for(const m of s.missions.filter(m=>m.status==='active'&&!this.manual.tactical.has(m.id))){
      const team=s.drones.filter(d=>d.missionId===m.id&&d.owner==='tactical');
      const pending=m.tasks.filter(t=>t.status==='pending');
      const sig=team.map(d=>d.id).sort().join()+'|'+pending.map(t=>t.id).join()+(this.askOff?'|q':'');
      if(this.sig[m.id]===sig)continue;this.sig[m.id]=sig;
      const chains={};for(const d of team)chains[d.id]=[];
      const busy=d=>d.state==='working'?1:0;
      for(const t of pending)for(const ty of TYPES){const n=t.need[ty]||0;if(!n)continue;
        const c=team.filter(d=>d.type===ty).sort((a,b)=>(chains[a.id].length+busy(a))-(chains[b.id].length+busy(b))).slice(0,n);
        c.forEach(d=>chains[d.id].push(t.id));
        if(c.length<n&&!this.askOff&&!this.asked.has(m.id+ty)){this.asked.add(m.id+ty);await this.act('tactical',{type:'DUO_REQUEST',missionId:m.id,droneType:ty,count:n-c.length,taskId:t.id});}
      }
      await this.act('tactical',{type:'DUO_PLAN',missionId:m.id,chains});
      // Drones that no task left on this mission can use go back to the hub for the strategic player
      const idle=team.filter(d=>!chains[d.id].length&&d.state!=='working'&&!pending.some(t=>t.need[d.type]));
      if(idle.length)await this.act('tactical',{type:'DUO_RELEASE',droneIds:idle.map(d=>d.id)});
    }
  }
}
module.exports={Bot,TYPES};
