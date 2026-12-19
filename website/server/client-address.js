import {BlockList,isIP} from 'node:net';
// https://www.cloudflare.com/ips-v4 and https://www.cloudflare.com/ips-v6
const CLOUDFLARE=['173.245.48.0/20','103.21.244.0/22','103.22.200.0/22','103.31.4.0/22','141.101.64.0/18','108.162.192.0/18','190.93.240.0/20','188.114.96.0/20','197.234.240.0/22','198.41.128.0/17','162.158.0.0/15','104.16.0.0/13','104.24.0.0/14','172.64.0.0/13','131.0.72.0/22',
 '2400:cb00::/32','2606:4700::/32','2803:f800::/32','2405:b500::/32','2405:8100::/32','2a06:98c0::/29','2c0f:f248::/32'];
const INTERNAL=['0.0.0.0/8','10.0.0.0/8','100.64.0.0/10','127.0.0.0/8','169.254.0.0/16','172.16.0.0/12','192.168.0.0/16','::1/128','fc00::/7','fe80::/10'];
function list(ranges){const out=new BlockList();for(const range of ranges){const [address,bits]=range.split('/');out.addSubnet(address,Number(bits),isIP(address)===6?'ipv6':'ipv4');}return out;}
const proxies=list([...CLOUDFLARE,...INTERNAL]);
const clean=value=>String(value||'').trim().replace(/^::ffff:/i,'');
const shared=address=>proxies.check(address,isIP(address)===6?'ipv6':'ipv4');

/** The buyer's own address. The site sits behind Cloudflare and then Railway, so req.ip alone can be a Cloudflare
 * address that many buyers share, and Tebex uses the address to choose the tax country. Cloudflare's header is
 * believed only when the request did arrive through a proxy. */
export function clientAddress(req){
 const peer=clean(req.ip);
 if(isIP(peer)&&!shared(peer))return peer;
 const visitor=clean(req.get('CF-Connecting-IP'));
 if(isIP(visitor)&&!shared(visitor))return visitor;
 // Never log the addresses themselves.
 if(req.app.get('trust proxy'))console.warn('Buyer address unavailable; Tebex may ask for the wrong country',JSON.stringify({header:Boolean(visitor)}));
 return peer;
}
