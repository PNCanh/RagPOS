package com.ragpos.rag_service.domain.model;

/** Closed vocabularies of the legal graph; the CHECK constraints in knowledge_db mirror them. */
public final class LegalEnums {

    private LegalEnums() {
    }

    public enum DocType { LUAT, NGHI_QUYET, NGHI_DINH, THONG_TU }

    public enum Field { THUE, DANG_KY_KD, HOA_DON, KE_TOAN, LAO_DONG, KHAC }

    public enum EffectiveStatus { CON_HIEU_LUC, SUA_DOI_BO_SUNG, HET_HIEU_LUC }

    public enum Level { CHUONG, DIEU, KHOAN, DIEM }

    public enum RelationType { GUIDES, AMENDS, REPLACES, REFERS }
}
