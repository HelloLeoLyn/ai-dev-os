package com.aidevos.orchestrator.network;

import java.util.Map;

/** Immutable per-attempt network decision; never resolves repository state. */
public record NetworkExecutionContext(String profileId,long profileVersion,ProxyMode mode,String protocol,String host,Integer port,String httpProxy,String httpsProxy,String socks5Proxy,String noProxy,long connectTimeout,long requestTimeout) {
 public static NetworkExecutionContext fromSnapshot(Map<String,Object> s){
  if(s==null||s.isEmpty()||s.get("networkProfileId")==null||s.get("networkMode")==null) throw new IllegalStateException("NETWORK_PROFILE_SNAPSHOT_REQUIRED");
  return new NetworkExecutionContext(String.valueOf(s.get("networkProfileId")),Long.parseLong(String.valueOf(s.getOrDefault("networkProfileVersion",0))),ProxyMode.valueOf(String.valueOf(s.get("networkMode"))),str(s,"protocol"),str(s,"host"),integer(s,"port"),str(s,"httpProxy"),str(s,"httpsProxy"),str(s,"socks5Proxy"),str(s,"noProxy"),longValue(s,"connectTimeout",0),longValue(s,"requestTimeout",0));
 }
 private static String str(Map<String,Object>s,String k){return s.get(k)==null?null:String.valueOf(s.get(k));}
 private static Integer integer(Map<String,Object>s,String k){return s.get(k)==null?null:Integer.valueOf(String.valueOf(s.get(k)));}
 private static long longValue(Map<String,Object>s,String k,long d){return s.get(k)==null?d:Long.parseLong(String.valueOf(s.get(k)));}
 public boolean loopback(String host){return "localhost".equalsIgnoreCase(host)||"127.0.0.1".equals(host)||"::1".equals(host);}
 public boolean bypass(String host){
  if(host==null||loopback(host)) return true;
  if(noProxy==null||noProxy.isBlank()) return false;
  for(String token:noProxy.split(",")){String t=token.trim(); if(t.isEmpty()) continue; if(t.equals("*")) return true; if(t.startsWith(".")) t=t.substring(1); if(host.equalsIgnoreCase(t)||host.toLowerCase().endsWith("."+t.toLowerCase())) return true;}
  return false;
 }
}
