"""Bind a successful Core verification to the runner, checkout and workflow attempt."""

import os
import re


PROFILES = {'Linux': 'linux', 'Windows': 'platform'}


def identity(platform):
    sha = os.environ['GITHUB_SHA']
    run = os.environ['GITHUB_RUN_ID']
    attempt = os.environ['GITHUB_RUN_ATTEMPT']
    if not re.fullmatch('[a-f0-9]{40}', sha) or not run.isdigit() or not attempt.isdigit():
        raise ValueError('Missing or invalid workflow identity')
    return f'{platform}-X64:{PROFILES[platform]}:{sha}:{run}:{attempt}'


def publish(name, value):
    with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as output:
        print(f'{name}={value}', file=output)


def record_verification(mode, sha):
    platform = os.environ['RUNNER_OS']
    if (os.environ['RUNNER_ARCH'] != 'X64' or mode != PROFILES[platform]
            or sha != os.environ['GITHUB_SHA']):
        raise ValueError('Unexpected Core runner, profile or checkout')
    publish('verified', identity(platform))


def confirm():
    platform = os.environ['RUNNER_OS']
    required = ['CHECKOUT', 'JAVA', 'DEPENDENCIES', 'VERIFY']
    if platform == 'Linux':
        required += ['FIXTURES', 'LINT']
    for step in required:
        if os.getenv(step) != 'success':
            raise ValueError(f'Core step did not succeed: {step}')
    expected = identity(platform)
    if os.getenv('VERIFIED') != expected:
        raise ValueError('Missing or stale Gradle verification')
    publish('confirmation', expected)


if __name__ == '__main__':
    confirm()
