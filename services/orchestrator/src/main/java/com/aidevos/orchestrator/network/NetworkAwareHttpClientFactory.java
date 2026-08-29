package com.aidevos.orchestrator.network;

import java.net.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class NetworkAwareHttpClientFactory {
	public record HttpClientObservation(HttpClient client, String cacheKey, Instant createdAt,
			ProxyMode networkMode, long networkVersion, NetworkRoute proxyRoute) {}
	private record CachedClient(HttpClient client, Instant createdAt) {}
	private final ProxyEnvironmentService proxyEnvironment; private final Map<String,CachedClient> clients=new ConcurrentHashMap<>();
	public NetworkAwareHttpClientFactory(ProxyEnvironmentService proxyEnvironment){this.proxyEnvironment=proxyEnvironment;}
	public HttpClient client(Duration timeout){return observation(null,timeout).client();}
	public HttpClient client(NetworkExecutionContext context, Duration timeout){return observation(null,context,timeout).client();}
	public HttpClientObservation observation(URI target, NetworkExecutionContext context, Duration timeout){
		if(context==null) throw new IllegalStateException("NETWORK_EXECUTION_CONTEXT_REQUIRED");
		HttpClient.Builder b=HttpClient.newBuilder().connectTimeout(timeout);
		b.proxy(new SnapshotProxySelector(context));
		HttpClient c=b.build();
		NetworkRoute route=target==null?null:(context.loopback(target.getHost())||context.mode()==ProxyMode.DIRECT?NetworkRoute.DIRECT:context.mode()==ProxyMode.CUSTOM?NetworkRoute.PROXY:NetworkRoute.SYSTEM);
		return new HttpClientObservation(c,context.profileId()+":"+context.profileVersion()+":"+timeout.toMillis(),Instant.now(),context.mode(),context.profileVersion(),route);
	}
	public HttpClientObservation observation(URI target,Duration timeout){ProxySettings s=proxyEnvironment.current();String key=s.getVersion()+":"+timeout.toMillis();CachedClient cached=clients.computeIfAbsent(key,k->new CachedClient(build(s,timeout),Instant.now()));NetworkRoute route=target==null?null:route(target,s);return new HttpClientObservation(cached.client(),key,cached.createdAt(),s.getMode(),s.getVersion(),route);}
	public NetworkRoute route(URI uri){ProxySettings s=proxyEnvironment.current();if(proxyEnvironment.bypass(uri.getHost())||s.getMode()==ProxyMode.DIRECT)return NetworkRoute.DIRECT;if(s.getMode()==ProxyMode.CUSTOM)return NetworkRoute.PROXY;return NetworkRoute.SYSTEM;}
	private NetworkRoute route(URI uri,ProxySettings s){if(proxyEnvironment.bypass(uri.getHost())||s.getMode()==ProxyMode.DIRECT)return NetworkRoute.DIRECT;if(s.getMode()==ProxyMode.CUSTOM)return NetworkRoute.PROXY;return NetworkRoute.SYSTEM;}
	private HttpClient build(ProxySettings s,Duration timeout){
		HttpClient.Builder builder=HttpClient.newBuilder().connectTimeout(timeout);
		if(s.getMode()==ProxyMode.DIRECT) builder.proxy(new RuntimeProxySelector(null,null,null,proxyEnvironment));
		else if(s.getMode()==ProxyMode.SYSTEM) {ProxySelector system=ProxySelector.getDefault();if(system!=null)builder.proxy(system);}
		else {Map<String,String> env=proxyEnvironment.environment();URI http=uri(env.get("HTTP_PROXY"));URI https=uri(env.get("HTTPS_PROXY"));URI socks=uri(env.get("ALL_PROXY"));List<URI> proxies=Arrays.asList(http,https,socks);builder.proxy(new RuntimeProxySelector(http,https,socks,proxyEnvironment));if(proxies.stream().filter(Objects::nonNull).anyMatch(value->value.getUserInfo()!=null))builder.authenticator(new ProxyAuthenticator(proxies));}
		return builder.build();
	}
	private URI uri(String value){return value==null||value.isBlank()?null:URI.create(value);}
	private static final class RuntimeProxySelector extends ProxySelector {private final URI http,https,socks;private final ProxyEnvironmentService bypass;RuntimeProxySelector(URI h,URI s,URI a,ProxyEnvironmentService b){http=h;https=s;socks=a;bypass=b;}public List<Proxy> select(URI target){if(bypass.bypass(target.getHost()))return List.of(Proxy.NO_PROXY);URI selected="https".equalsIgnoreCase(target.getScheme())?(https!=null?https:http):http;if(selected==null)selected=socks;if(selected==null)return List.of(Proxy.NO_PROXY);Proxy.Type type=selected.getScheme()!=null&&selected.getScheme().toLowerCase().startsWith("socks")?Proxy.Type.SOCKS:Proxy.Type.HTTP;return List.of(new Proxy(type,new InetSocketAddress(selected.getHost(),selected.getPort())));}public void connectFailed(URI u,SocketAddress a,java.io.IOException e){}}
	private static final class SnapshotProxySelector extends ProxySelector { private final NetworkExecutionContext c; SnapshotProxySelector(NetworkExecutionContext c){this.c=c;} public List<Proxy> select(URI u){if(c.bypass(u.getHost())||c.mode()==ProxyMode.DIRECT)return List.of(Proxy.NO_PROXY); if(c.mode()==ProxyMode.SYSTEM)return ProxySelector.getDefault()==null?List.of(Proxy.NO_PROXY):ProxySelector.getDefault().select(u); String raw="https".equalsIgnoreCase(u.getScheme())?c.httpsProxy():c.httpProxy(); if(raw==null||raw.isBlank())raw=c.socks5Proxy(); if(raw==null||raw.isBlank())throw new IllegalStateException("CUSTOM_PROXY_SNAPSHOT_INCOMPLETE"); URI p=URI.create(raw); if(p.getScheme()==null||p.getHost()==null||p.getPort()<1||p.getUserInfo()!=null)throw new IllegalStateException("CUSTOM_PROXY_SNAPSHOT_INCOMPLETE"); return List.of(new Proxy(p.getScheme().toLowerCase().startsWith("socks")?Proxy.Type.SOCKS:Proxy.Type.HTTP,new InetSocketAddress(p.getHost(),p.getPort())));} public void connectFailed(URI u,SocketAddress a,java.io.IOException e){} }
	private static final class ProxyAuthenticator extends Authenticator {private final List<URI> proxies;ProxyAuthenticator(List<URI> p){proxies=p;}protected PasswordAuthentication getPasswordAuthentication(){if(getRequestorType()!=RequestorType.PROXY)return null;for(URI u:proxies)if(u!=null&&u.getHost().equalsIgnoreCase(getRequestingHost())&&u.getPort()==getRequestingPort()&&u.getUserInfo()!=null){String[] parts=u.getUserInfo().split(":",2);return new PasswordAuthentication(parts[0],(parts.length>1?parts[1]:"").toCharArray());}return null;}}
}
