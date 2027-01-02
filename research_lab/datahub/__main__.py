import argparse
import json
from pathlib import Path
from .core import audit_riley,scan_wide,audit_video,digest,authorize
from .model import train
from research_lab.checkpoint import atomic_json


def main():
    cli=argparse.ArgumentParser(description="Data Hub: offline source audit and rights-gated learning")
    sub=cli.add_subparsers(dest="command",required=True)
    sub.add_parser("sources")
    sub.add_parser("insights")
    r=sub.add_parser("audit-riley");r.add_argument("--matches",type=Path,required=True);r.add_argument("--participants",type=Path,required=True)
    w=sub.add_parser("audit-kaggle");w.add_argument("--csv",type=Path,nargs="+",required=True)
    v=sub.add_parser("audit-video");v.add_argument("--reports",type=Path,nargs="+",required=True)
    h=sub.add_parser("hash-files");h.add_argument("paths",type=Path,nargs="+")
    t=sub.add_parser("learn-kaggle");t.add_argument("--csv",type=Path,nargs="+",required=True)
    t.add_argument("--manifest",type=Path,required=True);t.add_argument("--build",required=True)
    t.add_argument("--output",type=Path,required=True);t.add_argument("--epochs",type=int,default=20)
    for parser in (r,w,v):
        parser.add_argument("--output",type=Path)
    args=cli.parse_args()
    try:
        if args.command in {"sources","insights"}:
            filename="source_catalog.json" if args.command=="sources" else "knowledge_notes.json"
            result=json.loads(Path(__file__).with_name(filename).read_text(encoding="utf-8"))
        elif args.command=="audit-riley":
            result=audit_riley(args.matches,args.participants)
        elif args.command=="audit-kaggle":
            result=scan_wide(args.csv)[0]
        elif args.command=="audit-video":
            result=audit_video(args.reports)
        elif args.command=="hash-files":
            if len({p.name for p in args.paths})!=len(args.paths):
                raise ValueError("Duplicate filenames")
            result={p.name:digest(p) for p in args.paths}
        else:
            result=train(args.csv,args.manifest,args.output,build=args.build,epochs=args.epochs)["evaluation"]
        if args.command.startswith("audit-") and args.output:
            if args.output.exists():raise ValueError("Use new report path")
            atomic_json(args.output,result)
        print(json.dumps(result,ensure_ascii=False,indent=2))
    except (OSError,ValueError,KeyError,TypeError,IndexError) as exc:
        cli.error(str(exc))


if __name__=="__main__":main()
