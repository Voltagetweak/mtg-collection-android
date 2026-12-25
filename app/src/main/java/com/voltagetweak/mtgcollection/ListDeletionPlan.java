package com.voltagetweak.mtgcollection;

import org.json.*;
import java.io.IOException;
import java.util.*;

/** All selected revisions must still be current before deleting any list. */
final class ListDeletionPlan {
    static void validate(List<JSONObject> targets,JSONArray latest)throws Exception{
        if(targets.isEmpty())throw new IOException("No lists selected.");
        Map<String,JSONObject> byId=new HashMap<>();
        for(int i=0;i<latest.length();i++){JSONObject row=latest.getJSONObject(i);byId.put(row.getString("id"),row);}
        Set<String> seen=new HashSet<>();
        for(JSONObject target:targets){
            String id=target.getString("id");JSONObject row=byId.get(id);
            if(id.isEmpty()||!seen.add(id)||row==null||!row.getString("updated_at").equals(target.getString("updated_at")))
                throw new IOException("A selected list changed or is unavailable. Nothing was deleted. Sync and review again.");
        }
    }
}
