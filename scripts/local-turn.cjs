const os=require('os'); const Turn=require('node-turn');
const ips=Object.values(os.networkInterfaces()).flat().filter(x=>x&&x.family==='IPv4'&&!x.internal).map(x=>x.address);
const relay=ips.find(x=>x.startsWith('192.168.'))||ips[0];
const s=new Turn({listeningPort:3478, authMech:'long-term', credentials:{monet:'monetpass'}, relayIps:[relay], debugLevel:'OFF'});
s.start(); console.log('turn relay',relay); setInterval(()=>{},1<<30);
