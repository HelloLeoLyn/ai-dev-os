package com.aidevos.orchestrator.network;

import java.time.Instant;

/** A named, versioned network configuration referenced by an ExecutionRoute. */
public class NetworkProfile {
    private String profileId;
    private String displayName;
    private ProxyMode mode = ProxyMode.SYSTEM;
    private ProxyHostStrategy hostStrategy = ProxyHostStrategy.MANUAL;
    private String httpProxy;
    private String httpsProxy;
    private String socks5Proxy;
    /** Canonical proxy endpoint fields captured in route snapshots. */
    private String protocol;
    private String host;
    private Integer port;
    private String noProxy;
    private int connectTimeoutSeconds = 10;
    private int requestTimeoutSeconds = 60;
    private boolean enabled = true;
    private long version = 1;
    private Instant createdAt = Instant.now();
    private Instant updatedAt = Instant.now();

    public String getProfileId(){return profileId;} public void setProfileId(String v){profileId=v;}
    public String getDisplayName(){return displayName;} public void setDisplayName(String v){displayName=v;}
    public ProxyMode getMode(){return mode;} public void setMode(ProxyMode v){mode=v;}
    public ProxyHostStrategy getHostStrategy(){return hostStrategy;} public void setHostStrategy(ProxyHostStrategy v){hostStrategy=v;}
    public String getHttpProxy(){return httpProxy;} public void setHttpProxy(String v){httpProxy=v;}
    public String getHttpsProxy(){return httpsProxy;} public void setHttpsProxy(String v){httpsProxy=v;}
    public String getSocks5Proxy(){return socks5Proxy;} public void setSocks5Proxy(String v){socks5Proxy=v;}
    public String getProtocol(){return protocol;} public void setProtocol(String v){protocol=v;}
    public String getHost(){return host;} public void setHost(String v){host=v;}
    public Integer getPort(){return port;} public void setPort(Integer v){port=v;}
    public String getNoProxy(){return noProxy;} public void setNoProxy(String v){noProxy=v;}
    public int getConnectTimeoutSeconds(){return connectTimeoutSeconds;} public void setConnectTimeoutSeconds(int v){connectTimeoutSeconds=v;}
    public int getRequestTimeoutSeconds(){return requestTimeoutSeconds;} public void setRequestTimeoutSeconds(int v){requestTimeoutSeconds=v;}
    public boolean isEnabled(){return enabled;} public void setEnabled(boolean v){enabled=v;}
    public long getVersion(){return version;} public void setVersion(long v){version=v;}
    public Instant getCreatedAt(){return createdAt;} public void setCreatedAt(Instant v){createdAt=v;}
    public Instant getUpdatedAt(){return updatedAt;} public void setUpdatedAt(Instant v){updatedAt=v;}
}
