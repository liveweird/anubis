// The family's rule: No inline eslint-disable without a comment.
export default [
  {
    rules: {
      'eslint-comments/require-description': ['error', { ignore: ['eslint-enable'] }],
    },
  },
]
