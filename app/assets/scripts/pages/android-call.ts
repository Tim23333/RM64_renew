import { native } from 'cc';

export type AndroidCall = (owner: string, method: string, signature: string,
    ...args: (boolean | number | string)[]) => unknown;

// Keep reflection lazy. The web preview loads these modules without a JSB runtime.
export const callAndroid: AndroidCall = (owner, method, signature, ...args) =>
    native.reflection.callStaticMethod(owner, method, signature, ...args);
