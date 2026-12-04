from enum import Enum


class RagSettings(Enum):
    EMBEDDING_MODEL = 'sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2'
    DEVICE = 'cpu'
    EMBEDDING_BATCH_SIZE = 16

    SEMANTIC_WEIGHT = 0.75
    KEYWORD_WEIGHT = 0.25
    KEYWORD_BASE_WEIGHT = 0.7
    BM25_WEIGHT = 0.3
    BM25_EPSILON = 1e-5
    MIN_COSINE_SCORE = 0.45
    MIN_RETRIEVAL_SCORE = 0.40
    GRAPH_BONUS = 0.03
    GRAPH_SEED_COUNT = 3
    MAX_RETRIEVED_CHUNKS = 6

    MAX_CHUNK_TOKENS = 130
    SEMANTIC_BREAK_THRESHOLD = 0.25
    HEADING_PATTERNS = (
        r'^\s*PHẦN\s+',
        r'^\s*CHƯƠNG\s+',
        r'^\s*Mục\s+\d+',
        r'^\s*Điều\s+\d+[a-z]?[. :]?',
        r'^\s*\d+\.\s+',
        r'^\s*[a-zđ]\)\s+',
        r'^#{1,6}\s+',
    )

    DEFAULT_GEMINI_MODEL = 'gemini-3.5-flash-lite'
    GEMINI_TIMEOUT_SECONDS = 30
    GEMINI_MAX_ATTEMPTS = 2
    GEMINI_RETRY_DELAY_SECONDS = 1
    MAX_QUESTION_LENGTH = 2000
    NO_ANSWER = 'Hiện tại hệ thống chưa có câu trả lời cho bạn'
