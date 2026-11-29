"""perf 전용 내장 PostgreSQL(127.0.0.1:54330)에 SQL 파일이나 한 줄 SQL을 실행한다.

사용: python perf/run_sql.py perf/seed.sql   |   python perf/run_sql.py -c "SELECT 1"
"""
import sys

import pg8000.native

PORT = 54330  # 개발 DB(54329)에는 절대 연결하지 않는다


def main() -> None:
    if len(sys.argv) >= 3 and sys.argv[1] == "-c":
        sql = sys.argv[2]
    else:
        with open(sys.argv[1], encoding="utf-8") as f:
            sql = f.read()
    conn = pg8000.native.Connection("postgres", host="127.0.0.1", port=PORT, database="postgres")
    rows = None
    columns = None
    # 문장 단위로 실행 (마지막 SELECT 결과를 출력)
    for stmt in split(sql):
        rows = conn.run(stmt)
        columns = [c["name"] for c in conn.columns] if conn.columns else None
    if columns and rows is not None:
        print("\t".join(columns))
        for r in rows:
            print("\t".join(str(v) for v in r))
    conn.close()


def split(sql: str):
    """주석(--)을 지우고 세미콜론으로 나눈다 (시드 파일에는 문자열 속 세미콜론이 없다)."""
    lines = [line.split("--", 1)[0] if not line.strip().startswith("'") else line for line in sql.splitlines()]
    for part in "\n".join(lines).split(";"):
        if part.strip():
            yield part


if __name__ == "__main__":
    main()
