package com.voltagetweak.mtgcollection;

import java.util.*;
import java.util.regex.*;
import java.math.BigDecimal;
import org.json.*;

/** Conservative OCR suggestions and purchase patches; never auto-confirm a scan. */
final class PurchaseLogic {
    static int nameScore(String name,List<String> lines){
        String n=DeckLogic.normalize(name);
        if(n.isEmpty())return 0;
        int best=0;
        for(int i=0;i<lines.size();i++){
            String l=DeckLogic.normalize(lines.get(i));
            if(l.isEmpty())continue;
            if(l.equals(n))best=Math.max(best,i<4?120:95);
            else if((" "+l+" ").contains(" "+n+" "))best=Math.max(best,i<4?105:65);
            else if(i<4&&n.length()>=6&&l.length()>=6&&Math.abs(n.length()-l.length())<=2){
                int d=distance(n,l);
                if(d==1||d==2&&n.length()>=12)best=Math.max(best,80-d*5);
            }
        }
        // Split card / double-faced names: the photographed face may show only one title.
        if(name.contains(" // "))for(String face:name.split(" // "))best=Math.max(best,nameScore(face,lines));
        return best;
    }
    private static int distance(String a,String b){
        int[] row=new int[b.length()+1];for(int j=0;j<row.length;j++)row[j]=j;
        for(int i=1;i<=a.length();i++){int last=row[0];row[0]=i;for(int j=1;j<=b.length();j++){int old=row[j];row[j]=Math.min(Math.min(row[j]+1,row[j-1]+1),last+(a.charAt(i-1)==b.charAt(j-1)?0:1));last=old;}}
        return row[b.length()];
    }
    static String normalizedNumber(String n){return n.toLowerCase(Locale.ROOT).replaceFirst("^0+(?=[0-9])","");}
    static int printingScore(String set,String number,List<String> lines){
        if(set==null||number==null||set.isEmpty()||number.isEmpty())return 0;
        String expected=normalizedNumber(number);
        Pattern num=Pattern.compile("(?i)(?<![a-z0-9])0*([0-9]{1,6}[a-z]?)(?:\\s*/\\s*[0-9]{1,6})?(?![a-z0-9])");
        Pattern code=Pattern.compile("(?i)(?<![a-z0-9])"+Pattern.quote(set)+"(?![a-z0-9])");
        int start=Math.max(0,lines.size()-8);
        boolean foundCode=false,foundNumber=false;
        for(int i=start;i<lines.size();i++){
            String line=lines.get(i);boolean hasCode=code.matcher(line).find(),hasNumber=false;
            Matcher m=num.matcher(line);while(m.find())if(normalizedNumber(m.group(1)).equals(expected)){hasNumber=true;break;}
            foundCode|=hasCode;foundNumber|=hasNumber;
            if(hasCode&&hasNumber)return 100;
            if(hasCode)for(int j=Math.max(start,i-1);j<=Math.min(lines.size()-1,i+1);j++){Matcher other=num.matcher(lines.get(j));while(other.find())if(normalizedNumber(other.group(1)).equals(expected))return 90;}
        }
        return foundCode&&foundNumber?65:0;
    }
    static String amount(String raw)throws IllegalArgumentException{
        String s=raw.trim().replace(',','.');
        if(s.isEmpty())return "";
        if(!s.matches("[0-9]{1,9}(\\.[0-9]{1,2})?"))throw new IllegalArgumentException("Enter a NOK amount with up to two decimal places.");
        return new BigDecimal(s).toPlainString();
    }
    static JSONObject patch(JSONObject card,int copy,JSONObject saved,JSONObject version,String amount)throws Exception{
        if(copy<0||copy>=card.optInt("qty")||!DeckLogic.missing(card,copy,saved))throw new IllegalArgumentException("This copy is already owned, ordered or no longer available.");
        JSONObject patch=new JSONObject();patch.put(DeckLogic.key(card,copy),true);patch.put(DeckLogic.orderKey(card,copy),false);
        if(version!=null)patch.put(DeckLogic.version(card,copy),version);
        String parsed=amount(amount);
        if(!parsed.isEmpty()){
            Object old=saved.opt(DeckLogic.paid(card));
            BigDecimal existing=old==null||old==JSONObject.NULL?BigDecimal.ZERO:new BigDecimal(old.toString());
            if(existing.signum()<0)throw new IllegalArgumentException("Existing purchase total is invalid.");
            BigDecimal total=existing.add(new BigDecimal(parsed));
            if(!Double.isFinite(total.doubleValue()))throw new IllegalArgumentException("Purchase total is too large.");
            patch.put(DeckLogic.paid(card),total.doubleValue());
        }
        return patch;
    }
}
