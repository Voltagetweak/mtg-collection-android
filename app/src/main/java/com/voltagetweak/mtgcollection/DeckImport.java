package com.voltagetweak.mtgcollection;
import java.util.*;
import java.io.StringReader;
import org.xmlpull.v1.*;
final class DeckImport {
    private static String header(String s){return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]","");}
    private static int col(List<String> row,String... names){for(String n:names)for(int i=0;i<row.size();i++)if(header(row.get(i)).equals(n))return i;return -1;}
    private static String field(List<String> row,int i){return i>=0&&i<row.size()?row.get(i).trim():"";}
    private static List<List<String>> csv(String raw){List<List<String>> rows=new ArrayList<>();List<String> row=new ArrayList<>();StringBuilder field=new StringBuilder();boolean quoted=false;
        for(int i=0;i<raw.length();i++){char c=raw.charAt(i);if(c=='"'){if(quoted&&i+1<raw.length()&&raw.charAt(i+1)=='"'){field.append('"');i++;}else quoted=!quoted;}else if(!quoted&&c==','){row.add(field.toString());field.setLength(0);}else if(!quoted&&(c=='\r'||c=='\n')){if(c=='\r'&&i+1<raw.length()&&raw.charAt(i+1)=='\n')i++;row.add(field.toString());rows.add(row);row=new ArrayList<>();field.setLength(0);}else field.append(c);}
        if(quoted)throw new IllegalArgumentException("Unclosed CSV quote.");row.add(field.toString());rows.add(row);return rows;}
    private static void append(StringBuilder out,String qty,String name,String set,String number,String zone){
        if(!qty.matches("[0-9]{1,4}")||name.isEmpty()||name.contains("\n")||name.contains("\r"))throw new IllegalArgumentException("Invalid card row: "+name);
        String z=header(zone);if(z.equals("sideboard")||z.equals("side")||z.equals("maybeboard")||z.equals("companion")||z.equals("tokens"))throw new IllegalArgumentException("Unsupported zone: "+zone+". Remove those cards first.");
        if(!z.isEmpty()&&!Arrays.asList("main","mainboard","deck","commander","commanders").contains(z))throw new IllegalArgumentException("Unknown deck zone: "+zone);
        out.append(z.startsWith("commander")?"Commander\n":"Deck\n").append(qty).append(' ').append(name);
        if(!set.isEmpty()&&!number.isEmpty()){if(!set.matches("[A-Za-z0-9]{2,12}")||!number.matches("\\S+"))throw new IllegalArgumentException("Invalid printing: "+name);out.append(" (").append(set).append(") ").append(number);}
        out.append('\n');
    }
    static String toText(String raw)throws Exception{
        if(raw.length()>2000000)throw new IllegalArgumentException("File too large.");
        if(raw.startsWith("<"))return xml(raw);
        String first=raw.split("\\r?\\n",2)[0];if(!first.contains(","))return raw;
        List<List<String>> rows=csv(raw);List<String> h=rows.get(0);int name=col(h,"name","cardname","card"),qty=col(h,"quantity","qty","count","amount"),set=col(h,"setcode","editioncode","set"),num=col(h,"collectornumber","cardnumber","number"),zone=col(h,"board","zone","section","category");
        if(name<0||qty<0)return raw;
        StringBuilder out=new StringBuilder();for(int i=1;i<rows.size();i++){List<String> r=rows.get(i);if(r.stream().allMatch(String::isEmpty))continue;append(out,field(r,qty),field(r,name),field(r,set),field(r,num),field(r,zone));}
        return out.toString();
    }
    private static String attr(XmlPullParser p,String name){String v=p.getAttributeValue(null,name);return v==null?"":v;}
    private static String xml(String raw)throws Exception{
        if(raw.toUpperCase(Locale.ROOT).contains("<!DOCTYPE")||raw.toUpperCase(Locale.ROOT).contains("<!ENTITY"))throw new IllegalArgumentException("XML declarations are not supported.");
        XmlPullParser p=XmlPullParserFactory.newInstance().newPullParser();p.setInput(new StringReader(raw));StringBuilder out=new StringBuilder();String zone="";boolean recognized=false;
        for(int e=p.getEventType();e!=XmlPullParser.END_DOCUMENT;e=p.next()){if(e==XmlPullParser.START_TAG){String tag=p.getName();if(tag.equals("Deck")||tag.equals("cockatrice_deck"))recognized=true;
            if(tag.equals("zone"))zone=attr(p,"name");
            if(tag.equals("Cards"))append(out,attr(p,"Quantity"),attr(p,"Name"),"","",attr(p,"Sideboard").equalsIgnoreCase("true")?"sideboard":"main");
            if(tag.equals("card")&&!zone.isEmpty())append(out,attr(p,"number"),attr(p,"name"),"","",zone);
        }else if(e==XmlPullParser.END_TAG&&p.getName().equals("zone"))zone="";}
        if(!recognized||out.length()==0)throw new IllegalArgumentException("No supported deck cards in XML.");return out.toString();
    }
}
