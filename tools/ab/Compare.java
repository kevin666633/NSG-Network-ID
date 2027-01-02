package com.nsgmod.networkid;

import com.nsgmod.networkid.HostBindingsTest.*;
import com.nsgmod.networkid.NetworkIdEngine.CellContext;
public class Compare {
    private static void assertTrue(boolean b) {System.out.print(b+" "); }
    private static void assertFalse(boolean b) {System.out.print(b+" "); }
    private static void assertFalse(String m,boolean b) {System.out.print(m+" "+b+" "); }
    private static void assertEquals(Object expected,Object seen) {System.out.print(seen+" "); }
    private static void assertEquals(String m,Object expected,Object seen) {System.out.print(m+" "+seen+" "); }
    private static void assertNull(Object seen){System.out.print(seen+" ");}
    private static void assertNull(String m,Object seen){System.out.print(seen+" "+m+" ");}

    private static final String TITLE = "Common::Message::Message_Title";
    private static final String RECONFIG = "DL_DCCH / RRCReconfiguration";
    private static final String HEAD = "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 504990\n";
    private static final String RRC = HEAD + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n";
    private static String ZTE = RRC + "  spCellConfig\n   spCellConfigDedicated\n    pucch-PowerControl\n"
            + "     deltaF-PUCCH-f0 : 0\n     deltaF-PUCCH-f1 : -3\n     deltaF-PUCCH-f2 : 6\n"
            + "     deltaF-PUCCH-f3 : 0\n     deltaF-PUCCH-f4 : 0\n";
    private static final String ER = RRC + "  spCellConfig\n   spCellConfigDedicated\n    initialDownlinkBWP\n"
            + "     pdcch-Config -> setup\n      pdcch-DMRS-ScramblingID : 1019\n";
    private static final CellContext C = new CellContext("46000", null, null, 504990, 11);
    private final NetworkIdEngine engine = new NetworkIdEngine();
    private final DataSource ds = new DataSource();
    private NetworkScanner scan;
    private CellReader reader;
    private void add(long key, String title, String body) {
        ds.add(0, TITLE, key, title);
        ds.details.put(key, body);
    }
    private void start() throws Exception {
        HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        ds.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
        ds.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        reader = new CellReader(host, ds, 0, 300);
        scan = new NetworkScanner(host);
        scan.update(reader, "NR-SA", 1000);
        scan.scan(reader, 1000, true, () -> true);
    }
    private String sib(int id) {
        return HEAD + " Pdu Number : BCCH_DL_SCH\nbcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n  plmn-IdentityInfoList\n   [0]\n    cellIdentity : '"
                + String.format("%36s",Integer.toBinaryString(id)).replace(' ','0')
                + "'B\n servingCellConfigCommon\n  p0-nominal : -100\n";
    }
    private void ingest(long key,String body) {
        engine.ingest(SignalingParser.parse(RECONFIG,body), C, key);
    }
    public void historicDetailMustNotContaminateReusedPci() throws Exception {
        add(100,"SIB1",sib(1));
        add(110,RECONFIG,ER);
        add(200,"SIB1",sib(2));
        add(210,RECONFIG,ZTE);
        start();
        assertEquals("中兴", scan.result().nrVendor);
        assertTrue(scan.acceptDetail(reader, 110, ER));
        assertEquals("中兴", scan.result().nrVendor);
    }
    public void uplinkCompleteMustNotCountAsDownlink() throws Exception {
        add(100,"SIB1",sib(1)+"  p0-NominalWithGrant : -74\n");
        String ul = HEAD+" Pdu Number : UL_DCCH\nul-dcch -> c1 -> rrcReconfigurationComplete\n rrc-TransactionIdentifier : 1\n";
        add(110,"UL_DCCH / RRCReconfigurationComplete",ul);
        start();
        assertFalse(scan.result().hasSufficientNrSignaling("NR-SA"));
        scan.acceptDetail(reader, 110, ul);
        assertFalse("UL made SA sufficient: " + scan.result().nrVendor,scan.result().hasSufficientNrSignaling("NR-SA"));
    }
    public void separateBwpOffsetsMustNotMakeOneFingerprint() {
        ingest(100,RRC+"  spCellConfig\n   spCellConfigDedicated\n    uplinkConfig\n     uplinkBWP-ToAddModList\n"
                +"      [0]\n       bwp-Id : 1\n       bwp-Dedicated\n        pucch-Config -> setup\n         pucch-PowerControl\n          deltaF-PUCCH-f2 : 1\n"
                +"      [1]\n       bwp-Id : 2\n       bwp-Dedicated\n        pucch-Config -> setup\n         pucch-PowerControl\n          deltaF-PUCCH-f3 : 3\n");
        assertNull(engine.getResult(C).nrEvidence.toString(),engine.getResult(C).nrVendor);
    }
    public void releasedSecondaryMustDisappear() {
        ingest(100,RRC+"  sCellToAddModList\n   [0]\n    sCellIndex : 1\n    sCellConfigCommon\n     physCellId : 252\n"
                +"    sCellConfigDedicated\n     lte-CRS-ToMatchAround -> setup\n");
        assertEquals("SCell(252)", engine.getResult(C).formatCompactSummary("NR-SA"));
        ingest(110,RRC+"  sCellToReleaseList\n   [0] : 1\n");
        assertNull(engine.getResult(C).formatCompactSummary("NR-SA"));
    }
    public void releasedPrimaryDssMustDisappear() {
        String pre = RRC+"  spCellConfig\n   spCellConfigDedicated\n    lte-CRS-ToMatchAround -> ";
        ingest(100,pre+"setup\n");
        assertEquals("是",engine.getResult(C).dss);
        ingest(110,pre+"release\n");
        assertNull(engine.getResult(C).dss);
    }
    public void unrelatedMbsfnMustNotConfirmDss() {
        CellContext nr = new CellContext("46000", null, null, 151600, 10);
        CellContext lte = new CellContext("46000", 1850, 270, null, null);
        engine.ingest(SignalingParser.parse("SIB1","servingCellConfigCommon\n  frequencyShift7p5khz : true\n"),nr,200);
        assertEquals("疑似",engine.getResult(nr).dss);
        engine.ingest(SignalingParser.parse("SIB2","mbsfn-SubframeConfigList\n  MBSFN-SubframeConfig\n    radioframeAllocationPeriod : n4\n"),lte,100);
        assertEquals("疑似",engine.getResult(nr).dss);
    }
    public void oldTddMustNotReplaceNewFdd() {
        String old = "tdd-UL-DL-ConfigurationCommon\n  referenceSubcarrierSpacing : kHz30\n  pattern1\n"
                +"    dl-UL-TransmissionPeriodicity : ms5\n    nrofDownlinkSlots : 7\n    nrofDownlinkSymbols : 6\n"
                +"    nrofUplinkSlots : 2\n    nrofUplinkSymbols : 4\n";
        String next = "servingCellConfigCommon\n downlinkConfigCommon\n  frequencyInfoDL\n uplinkConfigCommon\n  initialUplinkBWP\n";
        engine.ingest(SignalingParser.parse("SIB1",old),C,100);
        engine.ingest(SignalingParser.parse("SIB1",next),C,200);
        assertTrue(engine.getResult(C).explicitFdd);
        engine.ingest(SignalingParser.parse("SIB1",old),C,100);
        assertNull(engine.getResult(C).tddSlot);
    }
    public void resumePausedDeepScan() throws Exception {
        add(100,RECONFIG,ZTE);
        for(int i=101;i<=125;i++)add(i,"Paging","unused");
        HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        ds.add(0,"NR5G::Serving_Cell::NR_ARFCN_SSB",1,504990);
        ds.add(0,"NR5G::Serving_Cell::NR_PCI",1,11);
        reader=new CellReader(host,ds,0,300);
        scan=new NetworkScanner(host);
        scan.update(reader,"NR-SA",1000);
        int[] n={0};
        assertFalse(scan.scan(reader,1000,true,()->true,()->++n[0]>16));
        for(int i=1;i<=3;i++)scan.scan(reader,1000+i*500,true,()->true);
        assertEquals("decoded="+ds.decoded,"中兴",scan.result().nrVendor);
    }
    public void standaloneLteEnquiryIsNotNr() throws Exception {
        String lte = "LTE RRC OTA Packet\n Physical Cell Id : 12\n Frequency : 1850\n"
                + "dl-dcch -> c1 -> ueCapabilityEnquiry\n ue-CapabilityRequest\n  [0] : eutra\n";
        add(100,"SIB1",sib(1));
        add(110,"DL_DCCH / UECapabilityEnquiry",lte);
        start();
        assertFalse(scan.result().hasSufficientNrSignaling("NR-SA"));
    }

    public void fr1MustNotBeReportedAsMmWave() {
        // Same FR1 ARFCN as NetworkIdTest.testSamsungRulesAndP0Suppression.
        ingest(100,RRC+"  spCellConfig\n   spCellConfigDedicated\n    uplinkConfig\n     initialUplinkBWP\n"
                +"      pucch-Config -> setup\n       pucch-PowerControl\n        deltaF-PUCCH-f0 : 0\n"
                +"        deltaF-PUCCH-f1 : 0\n        deltaF-PUCCH-f2 : 0\n        deltaF-PUCCH-f3 : 9\n");
        assertFalse(engine.getResult(C).nrVendor+" "+engine.getResult(C).nrEvidence,
                engine.getResult(C).nrEvidence.toString().contains("毫米波"));
    }
    public void evidenceMustNotInventSetup() {
        ingest(100,ZTE);
        assertEquals("中兴",engine.getResult(C).nrVendor);
        assertFalse(engine.getResult(C).nrEvidence.toString(),engine.getResult(C).nrEvidence.toString().contains("RRC Setup"));
    }
    public void noPauseControl() throws Exception {
        add(100,RECONFIG,ZTE);
        for(int i=101;i<=125;i++)add(i,"Paging","unused");
        start();
        assertEquals("中兴",scan.result().nrVendor);
    }
    public void bothOffsetsInSameBwpControl() {
        ingest(100,RRC+"  spCellConfig\n   spCellConfigDedicated\n    uplinkConfig\n     uplinkBWP-ToAddModList\n"
                +"      [0]\n       bwp-Id : 1\n       bwp-Dedicated\n        pucch-Config -> setup\n"
                +"         pucch-PowerControl\n          deltaF-PUCCH-f2 : 1\n          deltaF-PUCCH-f3 : 3\n");
        assertEquals("华为",engine.getResult(C).nrVendor);
    }
    public void samsungSetsInDifferentBwpMustNotCombine() {
        ingest(100,RRC+"  spCellConfig\n   spCellConfigDedicated\n    uplinkConfig\n     uplinkBWP-ToAddModList\n"
                +"      [0]\n       bwp-Id : 1\n       bwp-Dedicated\n        pucch-Config -> setup\n"
                +"         resourceSetToAddModList\n          [0]\n           pucch-ResourceSetId : 0\n"
                +"           resourceList { 10, 11, 12, 13, 14, 15, 16, 17 }\n"
                +"      [1]\n       bwp-Id : 2\n       bwp-Dedicated\n        pucch-Config -> setup\n"
                +"         resourceSetToAddModList\n          [0]\n           pucch-ResourceSetId : 1\n"
                +"           resourceList { 1, 2, 3, 4, 5, 6, 7, 8 }\n");
        assertNull(engine.getResult(C).nrEvidence.toString(),engine.getResult(C).nrVendor);
    }

    static void sample(String name, String sib, String rec) {
        NetworkIdEngine e=new NetworkIdEngine();
        e.setRatHint("NR-SA");
        e.ingest(SignalingParser.parse("SIB1",HEAD+"bcch-dl-sch -> c1 -> systemInformationBlockType1\n servingCellConfigCommon\n"+sib),C,100);
        e.ingest(SignalingParser.parse(RECONFIG,RRC+"  spCellConfig\n   spCellConfigDedicated\n"+rec),C,101);
        NetworkIdEngine.ResultSnapshot s=e.getResult(C);
        System.out.println(name+" | "+s.nrVendor+" "+s.nrEvidence+" SA="+s.hasSufficientNrSignaling("NR-SA"));
    }
    static void route(String hdr,String label) throws Exception{
        Compare x=new Compare();
        x.add(100,"SIB1",x.sib(1));
        x.add(110,RECONFIG,ER.replace(HEAD,hdr));
        x.start();
        System.out.println(label+" | "+x.scan.result().nrVendor+" "+x.scan.result().nrEvidence+" SA="+x.scan.result().hasSufficientNrSignaling("NR-SA"));
    }

    static void lateHeader(String extra,String label) throws Exception{
        Compare x=new Compare();
        x.add(110,RECONFIG,ER.replace(HEAD,"NR5G RRC OTA Packet\n")+extra);
        x.add(260,"SIB1",x.sib(1));
        HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        x.ds.add(0,"NR5G::Serving_Cell::NR_ARFCN_SSB",250,504990);
        x.ds.add(0,"NR5G::Serving_Cell::NR_PCI",250,11);
        CellReader reader=new CellReader(host,x.ds,0,300);
        NetworkScanner s=new NetworkScanner(host);
        s.update(reader,"NR-SA",1000);
        s.scan(reader,1000,true,()->true);
        System.out.println(label+" | "+s.result().nrVendor+" "+s.result().nrEvidence+" SA="+s.result().hasSufficientNrSignaling("NR-SA"));
    }
    static void lteRoute(int pci,int freq,String label) throws Exception{
        Compare x=new Compare();
        x.ds.add(0,"LTE::Serving_Cell::LTE_EARFCN_PCell_DL",1,1850);
        x.ds.add(0,"LTE::Serving_Cell::LTE_PCI_PCell",1,100);
        String lte="LTE RRC OTA Packet\n Physical Cell Id : "+pci+"\n Frequency : "+freq+"\n"
            +"deltaFList-PUCCH {\n  deltaF-PUCCH-Format1 deltaF0,\n  deltaF-PUCCH-Format1b deltaF3,\n"
            +"  deltaF-PUCCH-Format2 deltaF1,\n  deltaF-PUCCH-Format2a deltaF2,\n  deltaF-PUCCH-Format2b deltaF2\n}";
        x.add(110,"System Information: sib2,sib3",lte);
        HostBindings host=new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        CellReader reader=new CellReader(host,x.ds,0,300);
        NetworkScanner s=new NetworkScanner(host);
        s.update(reader,"LTE",1000);
        s.scan(reader,1000,true,()->true);
        System.out.println(label+" | "+s.result().lteVendor+" "+s.result().lteEvidence);
    }
    public static void main(String[] args) throws Exception{
        System.out.println("source="+NetworkIdEngine.class.getClassLoader());
        for(String name:new String[]{"historicDetailMustNotContaminateReusedPci","uplinkCompleteMustNotCountAsDownlink","separateBwpOffsetsMustNotMakeOneFingerprint","releasedSecondaryMustDisappear","releasedPrimaryDssMustDisappear","unrelatedMbsfnMustNotConfirmDss","oldTddMustNotReplaceNewFdd","resumePausedDeepScan","standaloneLteEnquiryIsNotNr","fr1MustNotBeReportedAsMmWave","evidenceMustNotInventSetup","noPauseControl","bothOffsetsInSameBwpControl","samsungSetsInDifferentBwpMustNotCombine"}){
            System.out.print(name+" | ");
            try {Compare.class.getMethod(name).invoke(new Compare());}catch(Throwable ex){ex.printStackTrace();}
            System.out.println();
        }
        ZTE=ZTE.replace("f1 : -3","f1 : -6").replace("f2 : 6","f2 : 7");
        System.out.print("oldZTE-station | ");new Compare().historicDetailMustNotContaminateReusedPci();System.out.println();
        System.out.print("oldZTE-pause | ");new Compare().resumePausedDeepScan();System.out.println();
        System.out.print("oldZTE-control | ");new Compare().noPauseControl();System.out.println();
        System.out.print("oldZTE-evidence | ");new Compare().evidenceMustNotInventSetup();System.out.println();
        String hw="  p0-nominal : -100\n  p0-NominalWithGrant : -74\n";
        String nok="  p0-nominal : -110\n  p0-NominalWithGrant : -100\n";
        String zte="  p0-nominal : -76\n  p0-NominalWithGrant : -96\n";
        String base="  p0-nominal : -100\n";
        String neutral="    tag-Id : 0\n";
        String power="    uplinkConfig\n     initialUplinkBWP\n      pusch-Config -> setup\n       pusch-PowerControl\n        p0-AlphaSets\n         [0]\n          alpha : ";
        String pdcch="    initialDownlinkBWP\n     pdcch-Config -> setup\n      pdcch-DMRS-ScramblingID : 11\n";
        String dmrs="    initialDownlinkBWP\n     pdsch-Config -> setup\n      dmrs-DownlinkForPDSCH-MappingTypeA -> setup\n       dmrs-Type : type2\n       maxLength : len2\n";
        String f="    uplinkConfig\n     initialUplinkBWP\n      pucch-Config -> setup\n       pucch-PowerControl\n";
        String pair="        deltaF-PUCCH-f2 : 1\n        deltaF-PUCCH-f3 : 3\n";
        sample("nokia",nok,neutral);
        sample("nokia-alpha",nok,power+"alpha1\n");
        sample("nokia-dmrs",nok,dmrs);
        sample("nokia-pci",nok,pdcch);
        sample("nokia-07",nok,power+"alpha07\n");
        sample("hw-cict",hw,neutral);
        sample("hw-cict-alpha07",hw,power+"alpha07\n");
        sample("hw-cict-alpha1",hw,power+"alpha1\n");
        sample("hw-cict-pci",hw,pdcch);
        sample("hw-grant+msg1","  p0-NominalWithGrant : -74\n  msg1-FrequencyStart : 8\n",neutral);
        sample("zte-msg1","  ranac : 1\n  msg1-FrequencyStart : 2\n",neutral);
        sample("zte-p0",zte,neutral);
        sample("zte-p0-pci",zte,pdcch);
        sample("zte-p0-dmrs",zte,dmrs);
        sample("hw-pair",base,f+pair);
        sample("hw-pair-f0",base,f+"        deltaF-PUCCH-f0 : 0\n"+pair);
        sample("hw-pair-disjoint-f0",base,f+pair+"     uplinkBWP-ToAddModList\n      [0]\n       bwp-Id : 1\n       bwp-Dedicated\n        pucch-Config -> setup\n         pucch-PowerControl\n          deltaF-PUCCH-f0 : 0\n");
        sample("fr1-mm",base,f+"        deltaF-PUCCH-f0 : 0\n        deltaF-PUCCH-f1 : 0\n        deltaF-PUCCH-f2 : 0\n        deltaF-PUCCH-f3 : 9\n");
        sample("single-beam","  ssb-PositionsInBurst\n   inOneGroup : '10000000'B\n",neutral);
        sample("dmrs",base,dmrs);
        sample("pci",base,pdcch);
        route(HEAD.replace("504990","635424").replace(": 11",": 65535"),"invalid-pci-other-frequency");
        route(HEAD.replace("504990","635424"),"valid-pci-other-frequency");
        route(HEAD,"valid-pci-current");
        lateHeader("","late-no-hop");
        lateHeader("    uplinkConfig\n     initialUplinkBWP\n      pusch-Config -> setup\n       pusch-PowerControl\n        hoppingId : 11\n","late-hop-11");
        lteRoute(65535,37900,"lte-invalid-other-frequency");
        lteRoute(100,37900,"lte-valid-other-frequency");
        lteRoute(100,1850,"lte-current");
        sample("hw-cict-alpha07-msg1",hw+"  msg1-FrequencyStart : 8\n",power+"alpha07\n");
        sample("hw-msg1","  msg1-FrequencyStart : 11\n",neutral);
        sample("zte-msg1-only","  msg1-FrequencyStart : 1\n",neutral);
        sample("zte-pair",base,"    pucch-PowerControl\n     deltaF-PUCCH-f1 : -6\n     deltaF-PUCCH-f2 : 7\n");
        sample("zte-new-pair",base,"    pucch-PowerControl\n     deltaF-PUCCH-f0 : 0\n     deltaF-PUCCH-f1 : -3\n     deltaF-PUCCH-f2 : 6\n     deltaF-PUCCH-f3 : 0\n     deltaF-PUCCH-f4 : 0\n");
    }
}

