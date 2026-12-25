#!/usr/bin/env python3
"""Copy only verified native dependency notices into the iOS App."""
import os
from pathlib import Path
import sys

repo = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(repo / 'tools/native'))
from ios_mobile_native import stage_notices

stage_notices(repo, Path(os.environ['TARGET_BUILD_DIR']), os.environ['UNLOCALIZED_RESOURCES_FOLDER_PATH'])
print('Verified and embedded iOS native dependency notices.')
