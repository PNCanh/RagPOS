import argparse
from .core import ROOT, LocalStore, Encoder
from .service import answer


def main():
    parser = argparse.ArgumentParser()
    subparsers = parser.add_subparsers(dest='cmd', required=True)
    subparsers.add_parser('index')
    subparsers.add_parser('chat')
    query_parser = subparsers.add_parser('query')
    query_parser.add_argument('question')
    args = parser.parse_args()

    store = LocalStore(ROOT / 'data' / 'index.sqlite')
    encoder = Encoder()

    if args.cmd == 'index':
        count = store.rebuild(ROOT / 'main' / 'resources' / 'knowledgebase', encoder)
        print('Indexed chunks:', count)
        return

    if args.cmd == 'chat':
        if not store.path.exists():
            count = store.rebuild(ROOT / 'main' / 'resources' / 'knowledgebase', encoder)
            print('Indexed chunks:', count)
        print('Đã sẵn sàng. Nhập /exit để kết thúc.')
        while True:
            try:
                question = input('\nBạn: ').strip()
            except (EOFError, KeyboardInterrupt):
                print('\nĐã kết thúc.')
                return
            if question.lower() in {'/exit', 'exit', 'quit'}:
                print('Đã kết thúc.')
                return
            if not question:
                continue
            result = answer(question, store, encoder)
            print('RAGPOS:', result['answer'])
        return

    result = answer(args.question, store, encoder)
    print(result['answer'])


if __name__ == '__main__':
    main()
