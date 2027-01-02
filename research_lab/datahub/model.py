"""Lightweight terminal outcome estimator for authorized Kaggle CSVs only.

This is retrospective classification, not a decision agent or causal model.
"""
from collections import Counter
import hashlib
import math
from pathlib import Path
from research_lab.checkpoint import atomic_json
from .core import FEATURES, authorize, scan_wide


def sigmoid(value):
    value=max(-35,min(35,value))
    return 1/(1+math.exp(-value))


def train(paths,manifest,output,*,build,seed=42,epochs=20):
    paths=list(paths);output=Path(output)
    if output.exists() or type(epochs) is not int or not 1<=epochs<=100 or type(seed) is not int:
        raise ValueError("Use new output, bounded epochs and integer seed")
    hashes=authorize(manifest,paths,"kaggle-tft-matches")
    report,rows=scan_wide(paths)
    # Verify again so the operator cannot accidentally train on a changed file.
    if authorize(manifest,paths,"kaggle-tft-matches")!=hashes:
        raise ValueError("Inputs changed")
    groups=sorted({mid for mid,b,_,_ in rows if b==build},
                  key=lambda mid:hashlib.sha256(f"{seed}:{mid}".encode()).digest())
    if len(groups)<10:
        raise ValueError("At least 10 complete feature-ready lobbies from one exact build required")
    test=set(groups[:max(2,len(groups)//5)])
    train_groups=set(groups)-test
    train_rows=[(v,int(rank<=4)) for mid,b,rank,v in rows if b==build and mid in train_groups]
    test_rows=[(v,int(rank<=4)) for mid,b,rank,v in rows if b==build and mid in test]
    means=[sum(v[i] for v,_ in train_rows)/len(train_rows) for i in range(len(FEATURES))]
    scales=[max(1,math.sqrt(sum((v[i]-means[i])**2 for v,_ in train_rows)/len(train_rows)))
            for i in range(len(FEATURES))]
    def transform(v): return [1.0]+[(x-means[i])/scales[i] for i,x in enumerate(v)]
    # full-batch gradient descent, deterministic, 5 features; no third-party libs/GPU.
    w=[0.0]*(len(FEATURES)+1)
    for _ in range(epochs):
        grad=[0.0]*len(w)
        for x,y in train_rows:
            z=transform(x)
            error=sigmoid(sum(a*b for a,b in zip(w,z)))-y
            for i,a in enumerate(z):grad[i]+=error*a
        for i in range(len(w)):
            w[i]-=0.15*(grad[i]/len(train_rows)+(0.01*w[i] if i else 0))
    predictions=[(sigmoid(sum(a*b for a,b in zip(w,transform(x)))),y) for x,y in test_rows]
    accuracy=sum((p>=0.5)==bool(y) for p,y in predictions)/len(predictions)
    brier=sum((p-y)**2 for p,y in predictions)/len(predictions)
    # A full held-out lobby is balanced by construction.
    model={"schema":1,"kind":"terminal-outcome-logistic-cpu","build":build,"features":FEATURES,
           "weights":w,"means":means,"scales":scales,"seed":seed,"epochs":epochs,"input_sha256":hashes,
           "evaluation":{"train_lobbies":len(train_groups),"test_lobbies":len(test),
                         "train_rows":len(train_rows),"test_rows":len(test_rows),
                         "accuracy":round(accuracy,6),"balanced_baseline":0.5,
                         "brier":round(brier,6),"constant_brier":0.25,
                         "split":"exact-match-ID grouped; not chronological; no cross-patch transfer"},
           "warning":"Terminal composition association; not policy, causation, current-meta or rank prediction."}
    if train_groups & test:
        raise RuntimeError("Group leak")
    atomic_json(output,model)
    return model
