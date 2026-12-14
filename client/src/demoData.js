export const DEMO_ITEM = {
  id: 1001,
  filename: 'Data Structures Course - Binary Tree Traversal.mp4',
  status: 'COMPLETED',
  uploadTime: '2026-07-10T14:30:00',
  transcriptText:
    'This lesson covers preorder, inorder, and postorder binary tree traversal and compares recursive and iterative implementations.',
}

export const DEMO_PLAN = {
  understoodGoal:
    'Understand the core video content, extract key conclusions, and provide timestamped evidence and actionable suggestions',
  tasks: [
    'Identify video chapters and key topics',
    'Combine ASR and keyframe OCR evidence',
    'Extract conclusions and verify them with the Critic',
  ],
}

export const DEMO_TRACE = {
  stageDurationMs: {
    VIDEO_CONTEXT: 12840,
    RETRIEVAL: 860,
    PLANNER: 1150,
    EXECUTOR: 3420,
    CRITIC: 1260,
  },
}

export const DEMO_EVALUATION = {
  structuredValid: true,
  evidenceSupportRate: 0.92,
  criticPassed: true,
}

export const DEMO_RESULT = `## Binary Tree Traversal Lesson Analysis

## Key conclusions
- Preorder visits the root, left subtree, then right subtree, making it useful for copying a tree.
- Inorder traversal of a binary search tree produces a sorted sequence.
- Recursion is more intuitive; iteration explicitly stores traversal state in a stack.

## Video evidence
- [02:05] ASR: The instructor introduces the preorder visit sequence.
- [02:08] OCR: The slide shows root → left subtree → right subtree.
- [08:42] ASR + OCR: Comparison of the recursive call stack and an explicit stack.

## Study suggestions
- Trace all three traversal orders on the same tree by hand.
- Implement recursive and iterative versions, focusing on the state stored in the stack.`
