package com.aidevos.orchestrator.bootstrap;

import com.aidevos.orchestrator.network.*;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Idempotently projects the legacy singleton settings into the default profile. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class NetworkProfileInitializer implements ApplicationRunner {
    private final NetworkProfileService profiles;
    private final NetworkSettingsRepository legacy;
    public NetworkProfileInitializer(NetworkProfileService profiles, NetworkSettingsRepository legacy){this.profiles=profiles;this.legacy=legacy;}
    @Override public void run(ApplicationArguments args){
        if(profiles.get("default")!=null)return;
        ProxySettings old=legacy.get();
        NetworkProfile p=new NetworkProfile(); p.setProfileId("default"); p.setDisplayName("Default Network");
        if(old!=null){p.setMode(old.getMode());p.setHostStrategy(old.getHostStrategy());p.setHttpProxy(sanitize(old.getHttpProxy()));p.setHttpsProxy(sanitize(old.getHttpsProxy()));p.setSocks5Proxy(sanitize(old.getSocks5Proxy()));p.setNoProxy(old.getNoProxy());p.setVersion(Math.max(1,old.getVersion())); String raw=old.getHttpProxy()!=null?old.getHttpProxy():old.getHttpsProxy()!=null?old.getHttpsProxy():old.getSocks5Proxy(); if(old.getMode()!=ProxyMode.CUSTOM){p.setProtocol(old.getMode().name().toLowerCase());p.setHost("");p.setPort(0);} else if(raw!=null){try{java.net.URI u=java.net.URI.create(raw);p.setProtocol(u.getScheme());p.setHost(u.getHost());p.setPort(u.getPort()); if(u.getUserInfo()!=null){p.setEnabled(false);p.setDisplayName("Default Network (reconfigure required)");}}catch(Exception ignored){ p.setEnabled(false); }} }
        profiles.save(p);
    }
    private String sanitize(String raw){if(raw==null)return null;try{java.net.URI u=java.net.URI.create(raw);return new java.net.URI(u.getScheme(),null,u.getHost(),u.getPort(),u.getPath(),u.getQuery(),u.getFragment()).toString();}catch(Exception e){return null;}}
}
