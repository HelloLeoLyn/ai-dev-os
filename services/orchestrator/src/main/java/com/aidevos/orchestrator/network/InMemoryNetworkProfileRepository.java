package com.aidevos.orchestrator.network;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnProperty(prefix="aidevos.persistence", name="type", havingValue="in-memory", matchIfMissing=true)
public class InMemoryNetworkProfileRepository implements NetworkProfileRepository {
    private final Map<String,NetworkProfile> values = new LinkedHashMap<>();
    public synchronized List<NetworkProfile> getAll(){return values.values().stream().toList();}
    public synchronized NetworkProfile get(String id){return values.get(id);}
    public synchronized void save(NetworkProfile p){values.put(p.getProfileId(),p);}
    public synchronized void delete(String id){values.remove(id);}
}
