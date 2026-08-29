package com.aidevos.orchestrator.persistence.postgresql;

import com.aidevos.orchestrator.network.*;
import java.util.List;

final class PostgresNetworkProfileRepository implements NetworkProfileRepository {
    private static final String TYPE="network-profile";
    private final PostgresDocumentStore store;
    PostgresNetworkProfileRepository(PostgresDocumentStore store){this.store=store;}
    public List<NetworkProfile> getAll(){return store.all(TYPE,NetworkProfile.class);}
    public NetworkProfile get(String id){return store.get(TYPE,id,NetworkProfile.class);}
    public void save(NetworkProfile p){store.put(TYPE,p.getProfileId(),p,null);}
    public void delete(String id){store.delete(TYPE,id);}
}
