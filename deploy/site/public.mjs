import {createWorker} from './family.mjs';

export default createWorker(request => fetch(request));
